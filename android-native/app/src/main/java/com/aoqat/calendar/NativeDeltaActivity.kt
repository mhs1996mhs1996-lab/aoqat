package com.aoqat.calendar
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.provider.OpenableColumns
import android.view.View
import android.widget.*
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.*
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Hidden file handler; no launcher, menu entry, dynamic loading or silent install. */
class NativeDeltaActivity:Activity(){
    private lateinit var result:TextView
    private lateinit var install:Button
    private lateinit var progress:ProgressBar
    private val worker=Executors.newSingleThreadExecutor()
    private var busy=false
    @Volatile private var ready:File?=null
    @Volatile private var expiresAt=0L
    private var offeredInstaller=false
    private val dir get()=File(cacheDir,"native-delta")
    private val build get()=packageManager.getPackageInfo(packageName,0).versionCode
    private fun allowed()=!BuildConfig.OWNER_PILOT_ENABLED&&packageName=="com.aoqat.calendar"&&BuildConfig.BUILD_TYPE=="release"
    private fun dp(n:Int)=(n*resources.displayMetrics.density+.5f).toInt()
    companion object { private val processing=AtomicBoolean(false) }
    override fun onCreate(saved:Bundle?){
        super.onCreate(saved)
        if(!allowed()){finish();return}
        window.statusBarColor=Color.rgb(232,242,244);window.navigationBarColor=Color.rgb(232,242,244)
        window.decorView.systemUiVisibility=View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        val panel=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;layoutDirection=View.LAYOUT_DIRECTION_RTL;gravity=android.view.Gravity.CENTER;setPadding(dp(24),dp(24),dp(24),dp(24));setBackgroundColor(Color.rgb(248,250,252))}
        fun label(s:String,size:Float)=TextView(this).apply{text=s;textSize=size;gravity=android.view.Gravity.CENTER;setTextColor(Color.rgb(26,45,76));setPadding(0,dp(9),0,dp(9))}
        panel.addView(label("تحديث أوقات الصلاة",23f))
        progress=ProgressBar(this);panel.addView(progress)
        result=label("جارٍ التحقق من ملف التحديث…",16f);panel.addView(result)
        install=Button(this).apply{text="متابعة التحديث";isAllCaps=false;visibility=View.GONE;setOnClickListener{installReady()}}
        val close=Button(this).apply{text="إغلاق";isAllCaps=false;setOnClickListener{finish()}}
        panel.addView(install);panel.addView(close);setContentView(panel)
        if(saved!=null){showError("أعد فتح التحديث من التطبيق أو مدير الملفات.");return}
        val online=intent.action==NativeDeltaFeed.ACTION
        val uri=try{incoming(intent)}catch(_:Exception){null}
        if(!online&&uri==null){showError("افتح ملف تحديث .aqd أو شاركه مع أوقات الصلاة.");return}
        if(online&&!NativeDeltaFeed.allowed(this)){finish();return}
        if(!processing.compareAndSet(false,true)){showError("هناك تحديث قيد الفحص بالفعل.");return}
        busy=true
        worker.execute{
            try{
                val cutoff=System.currentTimeMillis()-86400000L
                dir.listFiles()?.filter{it.name.startsWith("work-")&&it.lastModified()<cutoff}?.forEach{it.deleteRecursively()}
                File(dir,"install").listFiles()?.filter{it.name.startsWith("verified-")&&it.lastModified()<cutoff}?.forEach{it.delete()}
                val msg=if(online){
                    val m=NativeDeltaFeed.manifest(build)
                    prepare(m){out->NativeDeltaFeed.download(build,m,out)}
                }else{
                require(uri!=null && uri.scheme=="content" && uri.authority!=null && uri.authority!=packageName && !uri.authority!!.startsWith(packageName+"."))
                val named=try{contentResolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use{if(it.moveToFirst())it.getString(0) else null}}catch(_:Exception){null}
                val mime=intent.type
                if(mime!="application/vnd.aoqat.delta"&&mime!="application/x-aoqat-delta"){
                    require(named?.endsWith(".aqd",ignoreCase=true)==true||uri.path?.endsWith(".aqd",ignoreCase=true)==true)
                }
                prepare(null){out->contentResolver.openInputStream(uri)!!.use{NativeDeltaCodec.copyBounded(it,out,NativeDeltaCodec.MAX_PATCH+16400)}}
                }
                runOnUiThread{if(!isFinishing&&!isDestroyed){busy=false;progress.visibility=View.GONE;result.text=msg;install.visibility=View.VISIBLE;if(!online)installReady()}}
            }catch(_:Exception){
                runOnUiThread{if(!isFinishing&&!isDestroyed)showError("لم يتم تثبيت التحديث. تحقق من أن الملف أصلي ومخصص لهذا الإصدار ومن توفر المساحة. تطبيقك الحالي لم يتغير.")}
            }finally{processing.set(false)}
        }
    }
    @Suppress("DEPRECATION")
    private fun incoming(i:Intent):Uri?=when(i.action){
        Intent.ACTION_VIEW->i.data
        Intent.ACTION_SEND->if(android.os.Build.VERSION.SDK_INT>=33)i.getParcelableExtra(Intent.EXTRA_STREAM,Uri::class.java) else i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        else->null
    }
    private fun showError(s:String){busy=false;progress.visibility=View.GONE;install.visibility=View.GONE;result.text=s}
    private fun prepare(expected:JSONObject?,get:(OutputStream)->Unit):String{
        require(allowed());ready=null;expiresAt=0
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
            require(output.renameTo(apk));expiresAt=m.getLong("expiresAt");ready=apk
            return "✓ تم التحقق من الحزمة والتوقيع. البناء الجديد B"+m.getLong("targetBuild")+". جاهز للتثبيت."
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
        if(busy||!allowed()||offeredInstaller)return
        if(System.currentTimeMillis()>=expiresAt){showError("انتهت صلاحية ملف التحديث. اطلب ملفاً حديثاً.");return}
        if(!packageManager.canRequestPackageInstalls()){
            result.text="للمرة الأولى فقط، اسمح بتثبيت تحديثات أوقات الصلاة من هذا المصدر."
            try{startActivityForResult(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+packageName)),1571)}
            catch(_:Exception){result.text="اسمح بالتثبيت من إعدادات الهاتف ثم اضغط متابعة."}
            return
        }
        val uri=FileProvider.getUriForFile(this,packageName+".native-delta",apk)
        try{
            offeredInstaller=true
            startActivityForResult(Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),1572)
        }catch(_:Exception){offeredInstaller=false;result.text="تعذر فتح مثبت Android. لم تتغير النسخة الحالية."}
    }
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode==1571){
            if(packageManager.canRequestPackageInstalls())installReady()
            else result.text="لم يُمنح إذن التثبيت. يمكنك المتابعة أو إغلاق النافذة."
        }
        if(requestCode==1572){offeredInstaller=false;result.text="إذا لم يتم التثبيت، يمكنك المحاولة مجدداً أو الإغلاق."}
    }
    override fun onDestroy(){worker.shutdown();super.onDestroy()}
}
