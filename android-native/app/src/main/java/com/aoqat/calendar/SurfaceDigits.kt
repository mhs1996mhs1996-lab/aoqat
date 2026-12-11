package com.aoqat.calendar

import android.content.Context

/** Independent opt-in numeral preferences for launcher cards and the lock notification.
 * Never changes the device locale, prayer data, scheduling or other UI.
 * System-hosted Chronometer ticks are formatted by Android itself, not by this class.
 */
object SurfaceDigits {
    const val HOME="home"
    const val LOCK="lock"
    const val ENGLISH="en"
    const val ARABIC="ar"
    private const val PREFS="aoqat_surface_digits_v1"

    fun validSurface(surface:String)=surface==HOME||surface==LOCK
    private fun prefs(c:Context)=c.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
    fun read(c:Context,surface:String):String {
        if(!validSurface(surface))return ENGLISH
        return if(prefs(c).getString(surface,ENGLISH)==ARABIC)ARABIC else ENGLISH
    }
    fun save(c:Context,surface:String,mode:String):Boolean {
        if(!validSurface(surface)||mode !in setOf(ENGLISH,ARABIC))return false
        return prefs(c).edit().putString(surface,mode).commit()
    }
    fun convert(text:String,mode:String):String {
        val zero=if(mode==ARABIC)'٠' else '0'
        return buildString(text.length){
            for(ch in text){
                val n=when(ch){
                    in '0'..'9'->ch-'0'
                    in '٠'..'٩'->ch-'٠'
                    in '۰'..'۹'->ch-'۰'
                    else->-1
                }
                append(if(n>=0)zero+n else ch)
            }
        }
    }
    fun format(c:Context,surface:String,text:String)=if(BuildConfig.OWNER_PILOT_ENABLED)text else convert(text,read(c,surface))
}
