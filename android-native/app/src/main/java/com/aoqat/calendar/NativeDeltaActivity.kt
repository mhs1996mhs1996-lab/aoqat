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
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Hidden file handler; no launcher, menu entry, dynamic loading or silent install. */
open class NativeDeltaActivity:Activity(){
    private val privateTest get()=this is OwnerPrivateDeltaActivity
    private var privateTicket:OwnerPrivateTest.Ticket?=null
    private lateinit var result:TextView
    private lateinit var install:Button
    private lateinit var progress:ProgressBar
    private lateinit var retry:Button
    private var online=false
    private var detailsMode=false
    private lateinit var close:Button
    private var inputUri:Uri?=null
    @Volatile private var stageCode="U01"
    @Volatile private var stageText="فحص بيانات التحديث"
    private var lastProgress=-1
    private var lastPaint=0L
    private val worker=Executors.newSingleThreadExecutor()
    private var busy=false
    private var resumed=false
    private var pendingAutoInstall=false
    @Volatile private var ready:File?=null
    @Volatile private var expiresAt=0L
    private var offeredInstaller=false
    @Volatile private var reportTarget=0
    @Volatile private var reportSha=""
    @Volatile private var rolloutManifest:JSONObject?=null
    private var policyChecking=false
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
        detailsMode=intent.action in listOf(NativeDeltaNotice.DETAILS,NativeDeltaFeed.MANUAL)
        panel.addView(label(if(detailsMode)"تفاصيل التحديث" else "تحديث أوقات الصلاة",23f))
        progress=ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply{max=100;isIndeterminate=false};panel.addView(progress,LinearLayout.LayoutParams(-1,dp(12)))
        result=label("جارٍ التحقق من ملف التحديث…",16f);panel.addView(result)
        install=Button(this).apply{text="متابعة التحديث";isAllCaps=false;visibility=View.GONE;setOnClickListener{installReady()}}
        close=Button(this).apply{text=if(detailsMode)"لاحقاً" else "إغلاق";isAllCaps=false;setTextColor(Color.rgb(53,92,166));setOnClickListener{
            if(detailsMode&&reportTarget>build)NativeUpdateReports.record(this@NativeDeltaActivity,build,reportTarget,"deferred")
            finish()
        }}
        retry=Button(this).apply{text="إعادة المحاولة";isAllCaps=false;visibility=View.GONE;setOnClickListener{if(detailsMode)loadDetails() else startWork()}}
        panel.addView(install);panel.addView(retry);panel.addView(close);setContentView(panel)
        if(detailsMode){online=true;loadDetails();return}
        if(saved!=null){showError("أعد فتح التحديث من التطبيق أو مدير الملفات.");return}
        online=intent.action==NativeDeltaFeed.ACTION
        inputUri=try{incoming(intent)}catch(_:Exception){null}
        if(!online&&!privateTest&&inputUri==null){showError("افتح ملف تحديث .aqd أو شاركه مع أوقات الصلاة.");return}
        if(online&&!NativeDeltaFeed.allowed(this)){finish();return}
        startWork()
    }
    private fun loadDetails(){
        if(busy||!allowed())return
        val manual=intent.action==NativeDeltaFeed.MANUAL
        if(manual){
            val wait=NativeUpdateCheckGate.reserveManual(this)
            if(wait>0L){showError("يمكن التحقق مجدداً بعد "+((wait+59999L)/60000L)+" دقيقة.");return}
        }
        busy=true;reportTarget=0;install.visibility=View.GONE;retry.visibility=View.GONE
        progress.visibility=View.GONE;result.text="جارٍ التحقق من توفر التحديث…"
        worker.execute{
            val m=try{NativeDeltaFeed.compatible(this)}catch(_:Exception){null}
            if(manual){
                try{OwnerPrivateTest.check(this){!isFinishing&&!isDestroyed}}catch(_:Exception){}
            }
            runOnUiThread{
                if(isFinishing||isDestroyed)return@runOnUiThread
                busy=false
                if(m==null){
                    showError("لم يتم العثور على تحديث متوافق، أو تعذر الاتصال."+(if(manual)"\nيمكن التحقق يدوياً كل 30 دقيقة. تظهر تحديثات الاختبار بإشعار منفصل." else " يمكنك إعادة المحاولة."))
                    retry.visibility=if(manual)View.GONE else View.VISIBLE
                }else{
                    reportTarget=m.getInt("targetBuild")
                    if(manual)NativeUpdateReports.record(this,build,reportTarget,"detected")
                    val size=String.format(java.util.Locale.US,"%.2f",m.getLong("patchSize")/1000000.0)
                    result.text="البناء الحالي: B$build\nالبناء الجديد: B$reportTarget\nحجم التحديث: $size MB\n${if(NativeLatestRelease.isFull(m))"تحديث تراكمي كامل" else "تحديث تفاضلي مصغّر"}\nتم التحقق من بيانات التحديث"
                    install.text="تحديث الآن";install.setTextColor(Color.rgb(53,92,166));install.visibility=View.VISIBLE
                    install.setOnClickListener{
                        detailsMode=false;close.text="إغلاق";install.text="متابعة التحديث"
                        install.setOnClickListener{installReady()}
                        startWork()
                    }
                }
            }
        }
    }
    private fun startWork(){
        if(busy||!allowed())return
        val uri=inputUri
        retry.visibility=View.GONE;install.visibility=View.GONE;progress.visibility=View.VISIBLE;progress.progress=0
        if(!processing.compareAndSet(false,true)){showError("هناك تحديث قيد الفحص بالفعل.");retry.visibility=View.VISIBLE;return}
        reportTarget=0;reportSha="";rolloutManifest=null;busy=true;lastProgress=-1;lastPaint=0;phase("U01","فحص بيانات التحديث",0)
        worker.execute{
            try{
                val cutoff=System.currentTimeMillis()-86400000L
                dir.listFiles()?.filter{it.name.startsWith("work-")&&it.lastModified()<cutoff}?.forEach{it.deleteRecursively()}
                File(dir,"install").listFiles()?.filter{it.name.startsWith("verified-")&&it.lastModified()<cutoff}?.forEach{it.delete()}
                val msg=if(privateTest){
                    val t=OwnerPrivateTest.ticket(this,intent.getStringExtra("owner_test_ticket")?:error("Missing ticket"))?:error("Private test unavailable")
                    privateTicket=t;reportTarget=t.manifest.getInt("targetBuild")
                    val message=prepare(t.manifest){file->OwnerPrivateTest.download(this,t,file)}
                    expiresAt=minOf(expiresAt,t.expiry)
                    message
                }else if(online){
                    phase("U01","فحص بيانات التحديث",2)
                    val m=NativeDeltaFeed.compatible(this)
                    rolloutManifest=m
                    reportTarget=m.getInt("targetBuild")
                    NativeUpdateReports.record(this,build,reportTarget,"downloading")
                    if(NativeLatestRelease.isFull(m))prepareFull(m) else prepare(m){file->
                        var attempts=0
                        while(true){
                            try{file.outputStream().use{out->NativeDeltaFeed.download(build,m,out){n->paint(NativeDeltaProgress.percent(n,m.getLong("patchSize")+16400L,5,25))}};break}
                            catch(e:IOException){if(++attempts>=2)throw e;phase("U02","إعادة محاولة التنزيل",5)}
                        }
                    }
                }else{
                phase("U02","قراءة ملف التحديث",5)
                require(uri!=null && uri.scheme=="content" && uri.authority!=null && uri.authority!=packageName && !uri.authority!!.startsWith(packageName+"."))
                val named=try{contentResolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use{if(it.moveToFirst())it.getString(0) else null}}catch(_:Exception){null}
                val mime=intent.type
                if(mime!="application/vnd.aoqat.delta"&&mime!="application/x-aoqat-delta"){
                    require(named?.endsWith(".aqd",ignoreCase=true)==true||uri.path?.endsWith(".aqd",ignoreCase=true)==true)
                }
                prepare(null){file->file.outputStream().use{out->contentResolver.openInputStream(uri)!!.use{NativeDeltaCodec.copyBounded(it,out,NativeDeltaCodec.MAX_PATCH+16400)}}}
                }
                runOnUiThread{if(!isFinishing&&!isDestroyed){busy=false;progress.progress=100;result.text=msg;install.visibility=View.VISIBLE;pendingAutoInstall=true;maybeAutoInstall()}}
            }catch(e:NativeRolloutPolicy.Blocked){
                runOnUiThread{if(!isFinishing&&!isDestroyed){busy=false;showError("التحديث غير متاح لهذه الدفعة حالياً أو تعذر التحقق من سياسة التوزيع.");retry.visibility=View.VISIBLE}}
            }catch(_:Exception){
                val code=stageCode;val text=NativeDeltaProgress.error(code)
                if(reportTarget>build)NativeUpdateReports.record(this,build,reportTarget,"failed",code)
                runOnUiThread{if(!isFinishing&&!isDestroyed){showError("تعذر تجهيز التحديث ($code). $text\nتطبيقك الحالي لم يتغير.");retry.visibility=View.VISIBLE}}
            }finally{processing.set(false)}
        }
    }
    private fun phase(code:String,text:String,percent:Int){
        stageCode=code;stageText=text;paint(percent,true)
    }
    private fun paint(percent:Int,force:Boolean=false){
        val now=android.os.SystemClock.elapsedRealtime()
        if(!force&&(percent==lastProgress||now-lastPaint<120))return
        lastProgress=percent;lastPaint=now;val label=stageText
        runOnUiThread{if(!isFinishing&&!isDestroyed&&busy){progress.progress=percent;result.text="$label… $percent%"}}
    }
    @Suppress("DEPRECATION")
    private fun incoming(i:Intent):Uri?=when(i.action){
        Intent.ACTION_VIEW->i.data
        Intent.ACTION_SEND->if(android.os.Build.VERSION.SDK_INT>=33)i.getParcelableExtra(Intent.EXTRA_STREAM,Uri::class.java) else i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        else->null
    }
    private fun showError(s:String){busy=false;progress.visibility=View.GONE;install.visibility=View.GONE;result.text=s}
    private fun prepare(expected:JSONObject?,get:(File)->Unit):String{
        require(allowed());ready=null;expiresAt=0
        phase("U03","فحص مساحة التخزين",3)
        val work=File(dir,"work-"+java.util.UUID.randomUUID()).apply{require(mkdirs())}
        val bundle=File(work,"bundle");val ops=File(work,"ops");val output=File(work,"target.apk")
        try{
            phase("U04","فحص النسخة الحالية",4)
            require(applicationInfo.splitSourceDirs.isNullOrEmpty())
            val base=File(applicationInfo.sourceDir)
            phase("U03","فحص مساحة التخزين",4)
            val initial=if(expected==null)NativeDeltaCodec.MAX_PATCH*2+16L*1024*1024 else NativeDeltaProgress.requiredSpace(expected.getLong("patchSize"),expected.getLong("targetSize"))
            require(dir.usableSpace>initial)
            phase("U02",if(online)"تنزيل التحديث" else "قراءة ملف التحديث",5)
            get(bundle)
            phase("U05","التحقق من توقيع الحزمة",27)
            val m=DataInputStream(bundle.inputStream().buffered()).use{input->
                val magic=ByteArray(8);input.readFully(magic);require(magic.contentEquals(NativeDeltaCodec.magic))
                val length=input.readInt();require(length in 1..16384)
                val json=ByteArray(length);input.readFully(json)
                val manifest=JSONObject(String(json,Charsets.UTF_8))
                NativeDeltaManifest.verify(manifest,build,System.currentTimeMillis())
                if(expected!=null)require((NativeDeltaManifest.fields+"signature").all{manifest.getString(it)==expected.getString(it)})
                reportTarget=manifest.getInt("targetBuild");reportSha=manifest.getString("targetSha256")
                NativeUpdateReports.record(this,build,reportTarget,"downloaded")
                phase("U04","مطابقة بصمة النسخة الحالية",30)
                require(base.length()==manifest.getLong("baseSize")&&NativeDeltaCodec.hash(base){n->paint(NativeDeltaProgress.percent(n,base.length(),30,40))}==manifest.getString("baseSha256"))
                phase("U03","فحص مساحة التجهيز",41)
                require(dir.usableSpace>manifest.getLong("patchSize")+manifest.getLong("targetSize")+16L*1024*1024)
                phase("U06","فحص بصمة ملف الفرق",42)
                val digest=MessageDigest.getInstance("SHA-256")
                require(DigestOutputStream(ops.outputStream().buffered(),digest).use{NativeDeltaCodec.copyBounded(input,it,manifest.getLong("patchSize"))}==manifest.getLong("patchSize"))
                require(digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}==manifest.getString("patchSha256"))
                manifest
            }
            bundle.delete()
            phase("U07","إعادة بناء التطبيق",45)
            NativeDeltaCodec.apply(base,ops,output,m.getLong("targetSize")){n->paint(NativeDeltaProgress.percent(n,m.getLong("targetSize"),45,85))}
            phase("U08","مطابقة بصمة التطبيق الجديد",86)
            require(NativeDeltaCodec.hash(output){n->paint(NativeDeltaProgress.percent(n,m.getLong("targetSize"),86,96))}==m.getString("targetSha256"))
            phase("U09","فحص شهادة توقيع APK",97)
            verifyApk(output,m.getLong("targetBuild"))
            NativeUpdateReports.record(this,build,reportTarget,"verified")
            phase("U10","تجهيز مثبت Android",99)
            val installDir=File(dir,"install").apply{mkdirs()}
            val apk=File(installDir,"verified-"+java.util.UUID.randomUUID()+".apk")
            require(output.renameTo(apk));expiresAt=m.getLong("expiresAt");ready=apk
            return "✓ تم التحقق من الحزمة والتوقيع. البناء الجديد B"+m.getLong("targetBuild")+". جاهز للتثبيت."
        }finally{work.deleteRecursively()}
    }
    private fun prepareFull(m:JSONObject):String{
        require(allowed());ready=null;expiresAt=0
        NativeLatestRelease.verifyOffer(m,build,System.currentTimeMillis())
        val size=m.getLong("targetSize")
        val installDir=File(dir,"install").apply{mkdirs()}
        require(installDir.usableSpace>size+16L*1024*1024)
        val apk=File.createTempFile("verified-",".apk",installDir)
        var success=false
        try{
            phase("U02","تنزيل آخر إصدار معتمد",5)
            apk.outputStream().use{out->NativeLatestRelease.download(this,m,out){n->paint(NativeDeltaProgress.percent(n,size,5,85))}}
            reportSha=m.getString("targetSha256")
            NativeUpdateReports.record(this,build,reportTarget,"downloaded")
            phase("U08","مطابقة بصمة التطبيق الجديد",86)
            require(apk.length()==size&&NativeDeltaCodec.hash(apk){n->paint(NativeDeltaProgress.percent(n,size,86,96))}==reportSha)
            phase("U09","فحص شهادة توقيع APK",97)
            verifyApk(apk,m.getLong("targetBuild"))
            NativeUpdateReports.record(this,build,reportTarget,"verified")
            expiresAt=m.getLong("expiresAt");ready=apk;success=true
            return "✓ آخر إصدار معتمد B"+m.getLong("targetBuild")+" جاهز للتثبيت دون حذف بياناتك."
        }finally{if(!success)apk.delete()}
    }
    @Suppress("DEPRECATION")
    private fun verifyApk(file:File,target:Long){
        val flags=if(android.os.Build.VERSION.SDK_INT>=28)PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        phase("U09A","قراءة هوية APK",97)
        val signed=try{packageManager.getPackageArchiveInfo(file.absolutePath,flags)}catch(_:Exception){null}
        val candidate=signed?:packageManager.getPackageArchiveInfo(file.absolutePath,0)?:error("APK metadata unavailable")
        phase("U09B","مطابقة اسم الحزمة ورقم البناء",97)
        require(candidate.packageName==packageName)
        val version=if(android.os.Build.VERSION.SDK_INT>=28)candidate.longVersionCode else candidate.versionCode.toLong()
        require(version==target&&version>build)
        phase("U09C","قراءة شهادة النسخة المثبتة",97)
        val current=packageManager.getPackageInfo(packageName,flags)
        val old=if(android.os.Build.VERSION.SDK_INT>=28)current.signingInfo?.apkContentsSigners else current.signatures
        require(!old.isNullOrEmpty())
        val next=if(android.os.Build.VERSION.SDK_INT>=28)signed?.signingInfo?.apkContentsSigners else signed?.signatures
        phase("U09D","التحقق من توقيع APK الناتج",98)
        // Fall back only to independent cryptographic verification, never to trusting an unsigned file.
        val verified=if(!next.isNullOrEmpty())next.toSet() else {
            val sdk=android.os.Build.VERSION.SDK_INT
            val v=com.android.apksig.ApkVerifier.Builder(file)
                .setMinCheckedPlatformVersion(sdk).setMaxCheckedPlatformVersion(sdk).build().verify()
            require(v.isVerified&&v.signerCertificates.isNotEmpty())
            v.signerCertificates.map{android.content.pm.Signature(it.encoded)}.toSet()
        }
        phase("U09E","مطابقة شهادة التوقيع",98)
        require(old.toSet()==verified){"APK signer mismatch"}
    }

    private fun maybeAutoInstall(){
        if(resumed&&pendingAutoInstall){pendingAutoInstall=false;installReady()}
    }
    override fun onResume(){super.onResume();resumed=true;maybeAutoInstall()}
    override fun onPause(){resumed=false;super.onPause()}
    private fun installReady(){
        if(isFinishing||isDestroyed||!resumed)return
        pendingAutoInstall=false
        val apk=ready?.takeIf{it.isFile}?:return
        if(busy||!allowed()||offeredInstaller||policyChecking)return
        if(System.currentTimeMillis()>=expiresAt){showError("انتهت صلاحية ملف التحديث. اطلب ملفاً حديثاً.");return}
        if(!packageManager.canRequestPackageInstalls()){
            result.text="للمرة الأولى فقط، اسمح بتثبيت تحديثات أوقات الصلاة من هذا المصدر."
            try{startActivityForResult(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+packageName)),1571)}
            catch(_:Exception){result.text="اسمح بالتثبيت من إعدادات الهاتف ثم اضغط متابعة."}
            return
        }
        if(privateTest){
            val t=privateTicket?:return
            policyChecking=true;install.isEnabled=false;result.text="جارٍ إعادة فحص الاختبار الخاص…"
            worker.execute{
                val permitted=try{OwnerPrivateTest.ticket(this,t.id)?.let{it.hash==t.hash&&it.expiry>System.currentTimeMillis()}==true}catch(_:Exception){false}
                runOnUiThread{
                    policyChecking=false
                    if(isFinishing||isDestroyed)return@runOnUiThread
                    install.isEnabled=true
                    if(!permitted){result.text="انتهى الاختبار الخاص أو أُلغي أو تعذر الاتصال.";return@runOnUiThread}
                    if(resumed&&ready==apk&&System.currentTimeMillis()<expiresAt)launchInstaller(apk)
                }
            }
            return
        }
        if(online&&build>=166){
            val m=rolloutManifest?:return
            policyChecking=true;install.isEnabled=false;result.text="جارٍ إعادة فحص سياسة التوزيع…"
            worker.execute{
                val permitted=try{if(NativeLatestRelease.isFull(m))NativeLatestRelease.recheck(this,m) else NativeRolloutPolicy.requireAllowed(this,m);true}catch(_:Exception){false}
                runOnUiThread{
                    policyChecking=false
                    if(isFinishing||isDestroyed)return@runOnUiThread
                    install.isEnabled=true
                    if(!permitted){result.text="التوزيع متوقف لهذه الدفعة أو تعذر التحقق منه.";return@runOnUiThread}
                    if(!resumed||System.currentTimeMillis()>=expiresAt||ready!=apk)return@runOnUiThread
                    launchInstaller(apk)
                }
            }
            return
        }
        launchInstaller(apk)
    }
    private fun launchInstaller(apk:File){
        if(isFinishing||isDestroyed||!resumed||offeredInstaller||System.currentTimeMillis()>=expiresAt)return
        try{
            val uri=FileProvider.getUriForFile(this,packageName+".native-delta",apk)
            offeredInstaller=true;result.text="تم التحقق. أكّد التثبيت في نافذة Android.";install.text="إعادة فتح المثبّت"
            NativeUpdateReports.pending(this,build,reportTarget,reportSha)
            startActivityForResult(Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),1572)
        }catch(_:Exception){offeredInstaller=false;NativeUpdateReports.record(this,build,reportTarget,"failed","INSTALLER");result.text="تعذر فتح مثبت Android. لم تتغير النسخة الحالية."}
    }
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode==1571){
            if(packageManager.canRequestPackageInstalls()){pendingAutoInstall=true;maybeAutoInstall()}
            else {NativeUpdateReports.record(this,build,reportTarget,"unknown","PERMISSION");result.text="لم يُمنح إذن التثبيت. يمكنك المتابعة أو إغلاق النافذة."}
        }
        if(requestCode==1572){offeredInstaller=false;result.text="إذا لم يتم التثبيت، يمكنك المحاولة مجدداً أو الإغلاق."}
    }
    override fun onDestroy(){worker.shutdown();super.onDestroy()}
}
