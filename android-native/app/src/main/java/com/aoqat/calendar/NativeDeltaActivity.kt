package com.aoqat.calendar
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.*
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.*
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/** User-initiated download/import and system APK installer; no dynamic code loading. */
class NativeDeltaActivity:Activity(){
    private lateinit var result:TextView
    private lateinit var install:Button
    private lateinit var online:Button
    private lateinit var download:Button
    private lateinit var local:Button
    private val worker=Executors.newSingleThreadExecutor()
    private var busy=false
    @Volatile private var ready:File?=null
    @Volatile private var remoteManifest:JSONObject?=null
    private val dir get()=File(cacheDir,"native-delta")
    private val build get()=packageManager.getPackageInfo(packageName,0).versionCode
    private fun allowed()=!BuildConfig.OWNER_PILOT_ENABLED&&packageName=="com.aoqat.calendar"&&BuildConfig.BUILD_TYPE=="release"
    private fun dp(n:Int)=(n*resources.displayMetrics.density+.5f).toInt()
    override fun onCreate(saved:Bundle?){
        super.onCreate(saved)
        if(!allowed()){finish();return}
        window.statusBarColor=Color.rgb(232,242,244);window.navigationBarColor=Color.rgb(232,242,244)
        window.decorView.systemUiVisibility=View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        val scroll=ScrollView(this).apply{isFillViewport=true;setBackgroundColor(Color.rgb(248,250,252))}
        val panel=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;layoutDirection=View.LAYOUT_DIRECTION_RTL;setPadding(dp(18),dp(16),dp(18),dp(16));setBackgroundColor(Color.rgb(248,250,252))}
        fun label(s:String,size:Float)=TextView(this).apply{text=s;textSize=size;setTextColor(Color.rgb(26,45,76));setPadding(0,dp(7),0,dp(7))}
        fun button(s:String,action:()->Unit)=Button(this).apply{text=s;isAllCaps=false;minHeight=dp(48);setOnClickListener{if(!busy)action()};panel.addView(this)}
        panel.addView(label("التحديث الجزئي للتطبيق",21f))
        panel.addView(label("الرئيسية · بناء "+build+"\nتحميل الاختلافات فقط وإعادة تكوين APK الموقّع محلياً. التحديث التلقائي OTA يبقى مستقلاً.",14f))
        online=button("التحقق من تحديث جزئي"){checkRemote()}
        download=button("تحميل التحديث الجزئي"){val m=remoteManifest?:return@button
            runTask("جارٍ تحميل وإعادة تكوين التحديث…"){prepare(m){out->remote("patch.aqd"){i->NativeDeltaCodec.copyBounded(i,out,NativeDeltaCodec.MAX_PATCH+16400)}}}
        }
        local=button("اختيار ملف تحديث جزئي (.aqd)"){startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply{type="*/*";addCategory(Intent.CATEGORY_OPENABLE)},1561)}
        install=button("تثبيت التحديث المتحقق منه"){installReady()}
        result=label("لا يوجد ملف متحقق منه بعد.",14f);panel.addView(result)
        button("رجوع"){finish()}
        scroll.addView(panel);setContentView(scroll)
        uiBusy(false)
    }
    private fun uiBusy(v:Boolean){busy=v;online.isEnabled=!v;local.isEnabled=!v;download.isEnabled=!v&&remoteManifest!=null;install.isEnabled=!v&&ready?.isFile==true}
    private fun runTask(message:String,task:()->String){
        if(busy||!allowed())return
        uiBusy(true);result.text=message
        worker.execute{
            val msg=try{task()}catch(e:Exception){"تعذر إكمال التحديث الجزئي. "+(if(e is FileNotFoundException)"لا يوجد تحديث لهذا البناء أو تعذر فتح الملف." else "تحقق من الاتصال وتوافق البناء والتوقيع والمساحة. بقي التطبيق الحالي دون تغيير.")}
            runOnUiThread{if(!isFinishing&&!isDestroyed){result.text=msg;uiBusy(false)}}
        }
    }
    private fun root()="https://raw.githubusercontent.com/mhs1996mhs1996-lab/aoqat/production-delta/android-updates/native-delta/build-"+build+"/"
    private fun <T> remote(name:String,read:(InputStream)->T):T{
        require(name=="manifest.json"||name=="patch.aqd")
        val c=URL(root()+name).openConnection() as HttpURLConnection
        c.instanceFollowRedirects=false;c.connectTimeout=15000;c.readTimeout=30000;c.useCaches=false
        try{if(c.responseCode==404){if(name=="manifest.json")throw NoDeltaAvailable();throw FileNotFoundException()};require(c.responseCode==200);return c.inputStream.use(read)}
        finally{c.disconnect()}
    }
    private class NoDeltaAvailable:IOException()
    private fun checkRemote(){
        runTask("جارٍ التحقق من القناة الجزئية…"){
            remoteManifest=null
            val m=try{remote("manifest.json"){i->val b=ByteArrayOutputStream();NativeDeltaCodec.copyBounded(i,b,16384);JSONObject(b.toString("UTF-8"))}}catch(_:NoDeltaAvailable){return@runTask "✓ لا يوجد تحديث جزئي جديد حالياً. نسختك تعمل بصورة طبيعية."}
            NativeDeltaManifest.verify(m,build,System.currentTimeMillis())
            val base=File(applicationInfo.sourceDir)
            require(applicationInfo.splitSourceDirs.isNullOrEmpty()&&base.length()==m.getLong("baseSize")&&NativeDeltaCodec.hash(base)==m.getString("baseSha256"))
            remoteManifest=m
            "تحديث جزئي متاح · B"+m.getLong("targetBuild")+"\nحجم الفرق: "+String.format(java.util.Locale.US,"%.2f",m.getLong("patchSize")/1048576.0)+" ميگابايت. اضغط تحميل."
        }
    }
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode==1561&&resultCode==RESULT_OK){val uri=data?.data?:return
            runTask("جارٍ فحص الحزمة وإعادة تكوين APK…"){prepare(null){out->contentResolver.openInputStream(uri)!!.use{NativeDeltaCodec.copyBounded(it,out,NativeDeltaCodec.MAX_PATCH+16400)}}}
        }
    }
    private fun prepare(expected:JSONObject?,get:(OutputStream)->Unit):String{
        require(allowed());ready=null
        val work=File(dir,"work-"+java.util.UUID.randomUUID()).apply{require(mkdirs())}
        val bundle=File(work,"bundle");val ops=File(work,"ops");val output=File(work,"target.apk")
        try{
            require(applicationInfo.splitSourceDirs.isNullOrEmpty())
            val base=File(applicationInfo.sourceDir)
            require(dir.usableSpace>NativeDeltaCodec.MAX_PATCH*2+16L*1024*1024)
            bundle.outputStream().use(get)
            val m=DataInputStream(bundle.inputStream().buffered()).use{input->
                val magic=ByteArray(8);input.readFully(magic);require(magic.contentEquals(NativeDeltaCodec.magic))
                val length=input.readInt();require(length in 1..16384)
                val json=ByteArray(length);input.readFully(json)
                val manifest=JSONObject(String(json,Charsets.UTF_8))
                NativeDeltaManifest.verify(manifest,build,System.currentTimeMillis())
                if(expected!=null)require((NativeDeltaManifest.fields+"signature").all{manifest.getString(it)==expected.getString(it)})
                require(base.length()==manifest.getLong("baseSize")&&NativeDeltaCodec.hash(base)==manifest.getString("baseSha256"))
                require(dir.usableSpace>manifest.getLong("patchSize")+manifest.getLong("targetSize")+16L*1024*1024)
                require(ops.outputStream().use{NativeDeltaCodec.copyBounded(input,it,manifest.getLong("patchSize"))}==manifest.getLong("patchSize"))
                require(NativeDeltaCodec.hash(ops)==manifest.getString("patchSha256"))
                manifest
            }
            NativeDeltaCodec.apply(base,ops,output,m.getLong("targetSize"))
            require(NativeDeltaCodec.hash(output)==m.getString("targetSha256"))
            verifyApk(output,m.getLong("targetBuild"))
            val installDir=File(dir,"install").apply{mkdirs()}
            val apk=File(installDir,"verified-"+java.util.UUID.randomUUID()+".apk")
            require(output.renameTo(apk));ready=apk
            return "✓ تم التحقق من الحزمة والتوقيع. البناء الجديد B"+m.getLong("targetBuild")+". اضغط تثبيت التحديث."
        }finally{work.deleteRecursively()}
    }
    @Suppress("DEPRECATION")
    private fun verifyApk(file:File,target:Long){
        val flags=if(android.os.Build.VERSION.SDK_INT>=28)PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val current=packageManager.getPackageInfo(packageName,flags)
        val candidate=packageManager.getPackageArchiveInfo(file.absolutePath,flags)?:error("APK invalid")
        require(candidate.packageName==packageName)
        val version=if(android.os.Build.VERSION.SDK_INT>=28)candidate.longVersionCode else candidate.versionCode.toLong()
        require(version==target&&version>build)
        val old=if(android.os.Build.VERSION.SDK_INT>=28)current.signingInfo?.apkContentsSigners else current.signatures
        val next=if(android.os.Build.VERSION.SDK_INT>=28)candidate.signingInfo?.apkContentsSigners else candidate.signatures
        require(!old.isNullOrEmpty()&&!next.isNullOrEmpty()&&old.toSet()==next.toSet()){"APK signer mismatch"}
    }
    private fun installReady(){
        val apk=ready?.takeIf{it.isFile}?:return
        if(!allowed())return
        if(!packageManager.canRequestPackageInstalls()){
            result.text="اسمح بتثبيت التطبيقات من هذا المصدر، ثم ارجع واضغط تثبيت."
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+packageName)));return
        }
        val uri=FileProvider.getUriForFile(this,packageName+".native-delta",apk)
        try{startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))}
        catch(_:Exception){result.text="تعذر فتح مثبت Android. لم تتغير النسخة الحالية."}
    }
    override fun onDestroy(){worker.shutdown();super.onDestroy()}
}
