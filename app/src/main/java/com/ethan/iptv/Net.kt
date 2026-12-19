package com.ethan.iptv

import android.util.JsonReader
import android.util.JsonToken
import java.io.BufferedInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

object Net {
    const val UA = "VLC/3.0.20 LibVLC/3.0.20"
    /** Notre propre signature. Certains fournisseurs filtrent VLC sur les flux ; Soléa s'annonce alors sous son nom. */
    const val UA_SOLEA = "Solea/1.0 (Linux; Android) ExoPlayerLib/1.7.1"

    /** Ouvre une URL en suivant les redirections (y compris http → https) et décompresse le .gz. */
    fun open(address: String): InputStream {
        var u = address
        repeat(6) {
            val c = URL(u).openConnection() as HttpURLConnection
            c.setRequestProperty("User-Agent", UA)
            c.connectTimeout = 15_000
            c.readTimeout = 60_000
            c.instanceFollowRedirects = false
            val code = c.responseCode
            if (code in 300..399) {
                u = URL(URL(u), c.getHeaderField("Location")).toString()
                c.disconnect()
            } else {
                if (code >= 400) throw Exception("erreur HTTP $code")
                val s = BufferedInputStream(c.inputStream)
                s.mark(2)
                val gz = s.read() == 0x1f && s.read() == 0x8b
                s.reset()
                return if (gz) GZIPInputStream(s) else s
            }
        }
        throw Exception("trop de redirections")
    }

    fun text(url: String): String = open(url).bufferedReader().use { it.readText() }

    /** Lit un grand tableau JSON objet par objet, sans tout charger en mémoire (listes de films énormes). */
    fun readArray(url: String, fields: Set<String>, each: (Map<String, String>) -> Unit) {
        open(url).use { s ->
            val r = JsonReader(InputStreamReader(s, Charsets.UTF_8))
            if (r.peek() != JsonToken.BEGIN_ARRAY) return   // certains serveurs renvoient {} quand c'est vide
            r.beginArray()
            while (r.hasNext()) {
                if (r.peek() != JsonToken.BEGIN_OBJECT) {
                    r.skipValue()
                    continue
                }
                val m = HashMap<String, String>()
                r.beginObject()
                while (r.hasNext()) {
                    val k = r.nextName()
                    val t = r.peek()
                    if (k in fields && (t == JsonToken.STRING || t == JsonToken.NUMBER)) m[k] = r.nextString()
                    else r.skipValue()
                }
                r.endObject()
                each(m)
            }
            r.endArray()
        }
    }
}
