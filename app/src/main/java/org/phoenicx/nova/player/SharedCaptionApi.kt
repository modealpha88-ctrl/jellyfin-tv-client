package org.phoenicx.nova.player

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.phoenicx.nova.NovaApp
import org.phoenicx.nova.data.readResponse
import java.io.IOException
import java.util.concurrent.TimeUnit

internal data class CaptionVariant(val id:String,val label:String)
internal data class CaptionTrack(val cues:List<CaptionCue>,val selected:String,val variants:List<CaptionVariant>)

/** Use the same shared cache as the web player, not the provider's iframe.
 * Authorization never enters WebView and redirects are deliberately disabled. */
internal class SharedCaptionApi(private val profile:String) {
    private val app=NovaApp.instance
    private val api=app.api
    private val origin="https://silvrflix.devs.surf".toHttpUrl()
    private val client=api.http.newBuilder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).readTimeout(85,TimeUnit.SECONDS).callTimeout(90,TimeUnit.SECONDS).build()
    private val variantPattern=Regex("primary|[a-f0-9]{32}")
    private fun stillCurrent() = app.prefs.activeKey==profile && api.isLoggedIn
    private suspend fun header():String {
        check(stillCurrent()) {"Profile changed"}
        val server=api.server.toHttpUrlOrNull() ?: throw IOException("Silvrflix server is unavailable")
        if(!server.isHttps || server.port!=443 || server.username.isNotEmpty() || server.password.isNotEmpty() ||
            server.encodedPath!="/" || server.query!=null || server.fragment!=null ||
            server.host !in setOf("silvrflix.devs.surf","jellyfin.tail10db3f.ts.net"))
            throw IOException("Shared subtitles require the Silvrflix server.")
        if(server.host!="silvrflix.devs.surf") {
            // Only the known direct hostname for this same Jellyfin installation.
            if(api.webServerId()!="21fb22a5d96b4206a452e7b37c48ecc9") throw IOException("Different Jellyfin server")
        }
        check(stillCurrent()) {"Profile changed"}
        return api.authHeader()
    }
    suspend fun prepare(itemId:String, cacheOnly:Boolean, variant:String, alternate:Boolean):CaptionTrack = withContext(Dispatchers.IO) {
        require(Regex("[a-fA-F0-9]{32}").matches(itemId.replace("-","")) && variantPattern.matches(variant)) {"Invalid episode or track"}
        val auth=header()
        val body=JSONObject().put("itemId",itemId.replace("-","")).put("cacheOnly",cacheOnly)
            .put("variant",variant).put("alternate",alternate)
        val request=Request.Builder().url(origin.resolve("/silvrflix/subtitles/prepare")!!)
            .header("Authorization",auth).header("Cache-Control","no-store")
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        val data=client.newCall(request).readResponse { response ->
            val b=response.body ?: throw IOException("Subtitle service unavailable")
            val src=b.source(); if(src.request(65537)) throw IOException("Invalid subtitle response")
            val json=runCatching { JSONObject(src.readUtf8()) }.getOrNull()
            if(!response.isSuccessful) throw IOException(json?.optString("error")?.take(200)?.takeIf {it.isNotBlank()}
                ?: "Subtitle service unavailable (HTTP ${response.code})")
            json ?: throw IOException("Invalid subtitle response")
        }
        check(stillCurrent()) {"Profile changed"}
        val url=origin.resolve(data.optString("url")) ?: throw IOException("Invalid subtitle URL")
        if(!VidoraCaptionCore.validTrackUrl(url.toString())) throw IOException("Invalid subtitle URL")
        // The short-lived cache ticket is sufficient authorization. No token on file requests.
        val vtt=client.newCall(Request.Builder().url(url).header("Cache-Control","no-store").build()).readResponse { response ->
            if(!response.isSuccessful) throw IOException("Could not read cached subtitles")
            val b=response.body ?: throw IOException("Empty subtitle track")
            val src=b.source(); if(src.request(512*1024L+1)) throw IOException("Subtitle track too large")
            src.readUtf8()
        }
        check(stillCurrent()) {"Profile changed"}
        val selected=data.optString("selectedVariant","primary").takeIf(variantPattern::matches) ?: "primary"
        val rows=data.optJSONArray("variants")
        val variants=(0 until (rows?.length() ?: 0).coerceAtMost(4)).mapNotNull { i ->
            val row=rows?.optJSONObject(i) ?: return@mapNotNull null
            val id=row.optString("id").takeIf(variantPattern::matches) ?: return@mapNotNull null
            CaptionVariant(id,row.optString("label","English").take(180))
        }.ifEmpty {listOf(CaptionVariant(selected,"Cached English"))}
        CaptionTrack(VidoraCaptionCore.parseVtt(vtt),selected,variants)
    }
}
