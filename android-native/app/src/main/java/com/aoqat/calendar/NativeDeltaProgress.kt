package com.aoqat.calendar

internal object NativeDeltaProgress {
    fun percent(done:Long,total:Long,from:Int,to:Int):Int{
        require(total>0&&from in 0..100&&to in from..100)
        return from+((done.coerceIn(0,total)*(to-from))/total).toInt()
    }
    fun requiredSpace(patch:Long,target:Long):Long{
        require(patch in 1..NativeDeltaCodec.MAX_PATCH&&target in 1..NativeDeltaCodec.MAX_APK)
        return patch*2+target+16L*1024*1024+16400L
    }
    fun error(code:String)=when(code){
        "U01"->"تعذر جلب بيانات التحديث أو التحقق من توقيعها وصلاحيتها."
        "U02"->"تعذر تنزيل أو قراءة ملف التحديث. تحقق من الاتصال أو أعد اختيار الملف."
        "U03"->"تعذر تجهيز مساحة التخزين. تحقق من المساحة المتاحة للتطبيق."
        "U04"->"تعذر مطابقة النسخة المثبتة مع بصمة الأساس أو قراءة ملفها."
        "U05"->"بيانات الحزمة أو توقيعها أو صلاحيتها غير مقبولة."
        "U06"->"ملف الفرق ناقص أو بصمته غير مطابقة."
        "U07"->"تعذر إعادة بناء التطبيق من ملف الفرق."
        "U08"->"بصمة التطبيق الناتج غير مطابقة."
        "U09"->"تعذر قراءة APK الناتج أو مطابقة اسمه وبنائه وشهادة توقيعه."
        "U09A"->"تعذر قراءة معلومات APK الناتج."
        "U09B"->"اسم حزمة التطبيق أو رقم البناء غير مطابق."
        "U09C"->"تعذر قراءة شهادة النسخة المثبتة."
        "U09D"->"تعذر التحقق من توقيع APK الناتج."
        "U09E"->"شهادة APK الناتج لا تطابق النسخة المثبتة."
        "U10"->"تعذر حفظ APK المتحقق منه للتثبيت."
        else->"تعذر تجهيز التحديث."
    }
}
