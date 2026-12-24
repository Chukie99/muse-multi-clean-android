package com.museai.container

import android.content.Context
import org.json.JSONObject

/**
 * Profil region halaman: zona waktu + bahasa/locale yang dibaca halaman akun.
 * Harus mengikuti negara IP VPN terverifikasi (Cek IP), bukan negara HP.
 * Contoh bocor yang diperbaiki: IP Singapore tapi halaman membaca
 * Asia/Jakarta, sehingga Muse tetap mengira user di Indonesia.
 */
data class RegionProfile(
    val countryCode: String,
    val countryName: String,
    val timeZone: String,
    val language: String,
    val languages: List<String>
) {
    val label: String get() = "$countryName · $timeZone · $language"

    fun toJs(): String {
        val tz = JSONObject.quote(timeZone)
        val lang = JSONObject.quote(language)
        val langs = languages.joinToString(",") { JSONObject.quote(it) }
        // Injeksi paling awal (document-start bila didukung, plus
        // onPageStarted/onPageFinished sebagai cadangan):
        // - Intl.DateTimeFormat().resolvedOptions().timeZone/locale
        // - Date.getTimezoneOffset() sesuai zona target
        // - Date.toLocaleString dkk. default locale + zona target
        // - navigator.language / languages
        return """
(function(){
  try{
    var TZ=$tz, LANG=$lang, LANGS=[$langs];
    if(window.__museRegionTz===TZ && window.__museRegionLang===LANG) return;
    window.__museRegionTz=TZ; window.__museRegionLang=LANG;
    var OrigDTF=Intl.DateTimeFormat;
    function offsetMinutes(date){
      try{
        var parts=new OrigDTF('en-US',{timeZone:TZ,hourCycle:'h23',year:'numeric',month:'2-digit',day:'2-digit',hour:'2-digit',minute:'2-digit',second:'2-digit'}).formatToParts(date);
        var m={}; parts.forEach(function(p){m[p.type]=p.value;});
        var asUTC=Date.UTC(+m.year,+m.month-1,+m.day,+m.hour%24,+m.minute,+m.second);
        return Math.round((date.getTime()-asUTC)/60000);
      }catch(e){ return date.getTimezoneOffset(); }
    }
    function MuseDTF(locales,options){
      var opts={}; if(options){for(var k in options)opts[k]=options[k];}
      if(!opts.timeZone)opts.timeZone=TZ;
      return new OrigDTF(locales||LANG,opts);
    }
    MuseDTF.prototype=OrigDTF.prototype;
    MuseDTF.supportedLocalesOf=OrigDTF.supportedLocalesOf.bind(OrigDTF);
    try{Object.defineProperty(Intl,'DateTimeFormat',{value:MuseDTF,configurable:true,writable:true});}catch(e){Intl.DateTimeFormat=MuseDTF;}
    try{
      var origOffset=Date.prototype.getTimezoneOffset;
      Date.prototype.getTimezoneOffset=function(){return offsetMinutes(this);};
    }catch(e){}
    ['toLocaleString','toLocaleDateString','toLocaleTimeString'].forEach(function(name){
      try{
        var orig=Date.prototype[name];
        Date.prototype[name]=function(locales,options){
          var opts={}; if(options){for(var k in options)opts[k]=options[k];}
          if(!opts.timeZone)opts.timeZone=TZ;
          return orig.call(this,locales||LANG,opts);
        };
      }catch(e){}
    });
    try{Object.defineProperty(navigator,'language',{get:function(){return LANG;},configurable:true});}catch(e){}
    try{Object.defineProperty(navigator,'languages',{get:function(){return LANGS.slice();},configurable:true});}catch(e){}
    try{Object.defineProperty(navigator,'userLanguage',{get:function(){return LANG;},configurable:true});}catch(e){}
  }catch(e){}
})();
""".trimIndent()
    }

    companion object {
        // Negara umum Proton (free: US/NL/JP/RO/PL, plus negara berbayar
        // yang sering dipilih). Zona dari ipapi dipakai bila ada dan valid,
        // peta ini jadi cadangan + sumber bahasa/locale.
        private val MAP: Map<String, Triple<String, String, List<String>>> = mapOf(
            "SG" to Triple("Singapore", "Asia/Singapore", listOf("en-SG", "en")),
            "JP" to Triple("Japan", "Asia/Tokyo", listOf("ja-JP", "ja", "en")),
            "US" to Triple("United States", "America/New_York", listOf("en-US", "en")),
            "NL" to Triple("Netherlands", "Europe/Amsterdam", listOf("nl-NL", "nl", "en")),
            "RO" to Triple("Romania", "Europe/Bucharest", listOf("ro-RO", "ro", "en")),
            "PL" to Triple("Poland", "Europe/Warsaw", listOf("pl-PL", "pl", "en")),
            "DE" to Triple("Germany", "Europe/Berlin", listOf("de-DE", "de", "en")),
            "FR" to Triple("France", "Europe/Paris", listOf("fr-FR", "fr", "en")),
            "GB" to Triple("United Kingdom", "Europe/London", listOf("en-GB", "en")),
            "UK" to Triple("United Kingdom", "Europe/London", listOf("en-GB", "en")),
            "CH" to Triple("Switzerland", "Europe/Zurich", listOf("de-CH", "de", "en")),
            "CA" to Triple("Canada", "America/Toronto", listOf("en-CA", "en", "fr-CA")),
            "AU" to Triple("Australia", "Australia/Sydney", listOf("en-AU", "en")),
            "ES" to Triple("Spain", "Europe/Madrid", listOf("es-ES", "es", "en")),
            "IT" to Triple("Italy", "Europe/Rome", listOf("it-IT", "it", "en")),
            "SE" to Triple("Sweden", "Europe/Stockholm", listOf("sv-SE", "sv", "en")),
            "NO" to Triple("Norway", "Europe/Oslo", listOf("nb-NO", "nb", "en")),
            "DK" to Triple("Denmark", "Europe/Copenhagen", listOf("da-DK", "da", "en")),
            "FI" to Triple("Finland", "Europe/Helsinki", listOf("fi-FI", "fi", "en")),
            "BE" to Triple("Belgium", "Europe/Brussels", listOf("nl-BE", "nl", "fr-BE", "en")),
            "AT" to Triple("Austria", "Europe/Vienna", listOf("de-AT", "de", "en")),
            "CZ" to Triple("Czechia", "Europe/Prague", listOf("cs-CZ", "cs", "en")),
            "IE" to Triple("Ireland", "Europe/Dublin", listOf("en-IE", "en")),
            "PT" to Triple("Portugal", "Europe/Lisbon", listOf("pt-PT", "pt", "en")),
            "GR" to Triple("Greece", "Europe/Athens", listOf("el-GR", "el", "en")),
            "HU" to Triple("Hungary", "Europe/Budapest", listOf("hu-HU", "hu", "en")),
            "NZ" to Triple("New Zealand", "Pacific/Auckland", listOf("en-NZ", "en")),
            "BR" to Triple("Brazil", "America/Sao_Paulo", listOf("pt-BR", "pt", "en")),
            "MX" to Triple("Mexico", "America/Mexico_City", listOf("es-MX", "es", "en")),
            "AR" to Triple("Argentina", "America/Argentina/Buenos_Aires", listOf("es-AR", "es", "en")),
            "CL" to Triple("Chile", "America/Santiago", listOf("es-CL", "es", "en")),
            "CO" to Triple("Colombia", "America/Bogota", listOf("es-CO", "es", "en")),
            "KR" to Triple("South Korea", "Asia/Seoul", listOf("ko-KR", "ko", "en")),
            "TW" to Triple("Taiwan", "Asia/Taipei", listOf("zh-TW", "zh", "en")),
            "HK" to Triple("Hong Kong", "Asia/Hong_Kong", listOf("zh-HK", "zh", "en")),
            "IN" to Triple("India", "Asia/Kolkata", listOf("en-IN", "en", "hi-IN")),
            "MY" to Triple("Malaysia", "Asia/Kuala_Lumpur", listOf("ms-MY", "ms", "en")),
            "TH" to Triple("Thailand", "Asia/Bangkok", listOf("th-TH", "th", "en")),
            "VN" to Triple("Vietnam", "Asia/Ho_Chi_Minh", listOf("vi-VN", "vi", "en")),
            "PH" to Triple("Philippines", "Asia/Manila", listOf("en-PH", "en", "fil-PH")),
            "ID" to Triple("Indonesia", "Asia/Jakarta", listOf("id-ID", "id", "en")),
            "ZA" to Triple("South Africa", "Africa/Johannesburg", listOf("en-ZA", "en")),
            "AE" to Triple("United Arab Emirates", "Asia/Dubai", listOf("ar-AE", "ar", "en")),
            "TR" to Triple("Turkey", "Europe/Istanbul", listOf("tr-TR", "tr", "en")),
            "IS" to Triple("Iceland", "Atlantic/Reykjavik", listOf("is-IS", "is", "en")),
            "LU" to Triple("Luxembourg", "Europe/Luxembourg", listOf("fr-LU", "fr", "en")),
            "EE" to Triple("Estonia", "Europe/Tallinn", listOf("et-EE", "et", "en")),
            "LV" to Triple("Latvia", "Europe/Riga", listOf("lv-LV", "lv", "en")),
            "LT" to Triple("Lithuania", "Europe/Vilnius", listOf("lt-LT", "lt", "en")),
            "SK" to Triple("Slovakia", "Europe/Bratislava", listOf("sk-SK", "sk", "en")),
            "SI" to Triple("Slovenia", "Europe/Ljubljana", listOf("sl-SI", "sl", "en")),
            "HR" to Triple("Croatia", "Europe/Zagreb", listOf("hr-HR", "hr", "en")),
            "BG" to Triple("Bulgaria", "Europe/Sofia", listOf("bg-BG", "bg", "en")),
            "RS" to Triple("Serbia", "Europe/Belgrade", listOf("sr-RS", "sr", "en")),
            "UA" to Triple("Ukraine", "Europe/Kyiv", listOf("uk-UA", "uk", "en")),
            "MD" to Triple("Moldova", "Europe/Chisinau", listOf("ro-MD", "ro", "en")),
            "AL" to Triple("Albania", "Europe/Tirane", listOf("sq-AL", "sq", "en")),
            "MT" to Triple("Malta", "Europe/Malta", listOf("en-MT", "en", "mt-MT")),
            "CY" to Triple("Cyprus", "Asia/Nicosia", listOf("el-CY", "el", "en"))
        )

        fun forCountry(codeRaw: String, nameRaw: String, ipTimeZone: String): RegionProfile? {
            val code = codeRaw.trim().uppercase()
            if (code.length != 2) return null
            val mapped = MAP[code]
            val tz = ipTimeZone.trim().takeIf { it.contains('/') }
                ?: mapped?.second
                ?: return null
            val langs = mapped?.third ?: listOf("en-$code", "en")
            val name = nameRaw.trim().ifBlank { mapped?.first ?: code }
            return RegionProfile(code, name, tz, langs.first(), langs)
        }
    }
}

/** Negara terakhir terverifikasi dari Cek IP, disimpan persisten. */
object RegionStore {
    private const val PREFS = "region_profile"

    fun current(context: Context): RegionProfile? {
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val code = p.getString("code", null) ?: return null
        val tz = p.getString("tz", null) ?: return null
        val lang = p.getString("lang", null) ?: return null
        val langs = (p.getString("langs", lang) ?: lang).split(",").filter { it.isNotBlank() }
        return RegionProfile(
            code,
            p.getString("name", code) ?: code,
            tz,
            lang,
            langs.ifEmpty { listOf(lang) }
        )
    }

    fun verifiedAtMs(context: Context): Long =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong("verified_at", 0L)

    /** Simpan; return true kalau profil berubah dari sebelumnya. */
    fun save(context: Context, profile: RegionProfile): Boolean {
        val before = current(context)
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString("code", profile.countryCode)
            .putString("name", profile.countryName)
            .putString("tz", profile.timeZone)
            .putString("lang", profile.language)
            .putString("langs", profile.languages.joinToString(","))
            .putLong("verified_at", System.currentTimeMillis())
            .apply()
        return before != profile
    }
}
