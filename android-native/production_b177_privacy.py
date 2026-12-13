"""Main-only policy extension; do not edit the immutable signed pilot snapshot."""
import json
import re
from html import escape

SECTION={
  "title": "تقارير التحديثات الاختيارية",
  "paragraphs": [
    "في إصدارات أندرويد التي تدعم تقارير التحديثات، المشاركة اختيارية ومتوقفة ما لم توافق عليها صراحة. بعد الموافقة يحاول التطبيق التسجيل تلقائياً لدى خدمة Supabase باستخدام معرّف عشوائي خاص بالتثبيت وبيانات تحقق خاصة به، دون حساب أو رمز ربط ترسله للمالك.",
    "قد تُرسل نوع الجهاز وإصدار أندرويد ورقم البناء وحالة اكتشاف التحديث وإنشاء إشعاره والتنزيل والتحقق والتثبيت ورموز الأخطاء. إنشاء الإشعار لا يعني أن المستخدم قرأه. لا تُرسل الأسماء أو أرقام الهاتف أو الموقع أو محتوى المصحف أو التصاميم ضمن هذه التقارير. البلاغ الفني النصي اختياري؛ لا تكتب فيه معلومات شخصية أو كلمات مرور.",
    "تُستخدم التقارير لتقييم نجاح التحديثات وتشخيص الأعطال، ويطّلع عليها مالك التطبيق المخوّل. عند انقطاع الاتصال قد تحفظ التقارير محلياً لإعادة المحاولة. يمكن إيقاف المشاركة أو طلب حذف التقارير من الخادم من «تقارير التحديثات الاختيارية» داخل سياسة الخصوصية. يتطلب تأكيد الحذف اتصالاً بالخدمة؛ مسح التطبيق أو الإيقاف المحلي وحده لا يحذف ما أُرسل سابقاً. رفض المشاركة لا يمنع الصلاة أو التحديث."
  ]
}
OLD="20 تشرين الثاني 2026"
NEW="13 كانون الأول 2026"

def apply(release,bundle,root):
    name="js/web-menu-order.js"
    before=release[name].decode("utf-8")
    match=re.search(r'const PRIVACY_SECTIONS=(\[[\s\S]*?\]);\s*function privacyView\(',before)
    if not match: raise RuntimeError("Missing embedded privacy policy")
    sections=json.loads(match.group(1))
    if len(sections)!=7: raise RuntimeError("Unexpected policy source")
    sections.insert(3,SECTION)
    after=before[:match.start(1)]+json.dumps(sections,ensure_ascii=False,separators=(",",":"))+before[match.end(1):]
    after=after.replace(OLD,NEW)
    if bundle.count(before.strip())!=1: raise RuntimeError("Bundled privacy source differs")
    release[name]=after.encode("utf-8")
    page=(root/"privacy.html").read_text(encoding="utf-8")
    anchor='<section><h2>أذونات الهاتف</h2>'
    if page.count(anchor)!=1: raise RuntimeError("Missing web policy anchor")
    block='<section><h2>'+escape(SECTION["title"])+'</h2>\n'+''.join('<p>'+escape(p)+'</p>\n' for p in SECTION["paragraphs"])+'</section>\n'
    release["privacy.html"]=page.replace(anchor,block+anchor).replace(OLD,NEW).encode("utf-8")
    return bundle.replace(before.strip(),after.strip())
