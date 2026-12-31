package org.phoenicx.nova.player

import org.json.JSONObject
import java.net.URI
import kotlin.math.abs

internal data class CaptionSample(val time:Double,val at:Long,val playing:Boolean)
internal data class CaptionCue(val start:Double,val end:Double,val text:String)
internal data class VidoraIdentity(val type:String,val id:String,val season:String?,val episode:String?)
internal data class CaptionEvent(val kind:String,val time:Double)

internal object VidoraCaptionCore {
    private val mediaPath = Regex("/(movie|tv)/([1-9]\\d{0,11})(?:/(\\d+)/([1-9]\\d*))?")
    private val ticketPath = Regex("/silvrflix/subtitles/[a-f0-9]{64}\\.vtt")
    private val cueTime = Regex("^(\\d{2,3}:\\d{2}:\\d{2}\\.\\d{3}|\\d{2}:\\d{2}\\.\\d{3})\\s+-->\\s+(\\d{2,3}:\\d{2}:\\d{2}\\.\\d{3}|\\d{2}:\\d{2}\\.\\d{3})(?:\\s.*)?$")
    private fun exactOrigin(url:URI,host:String) =
        url.scheme == "https" && url.host == host && url.userInfo == null && url.port in listOf(-1,443)
    fun identity(url:String):VidoraIdentity? {
        val u = runCatching { URI(url) }.getOrNull() ?: return null
        if (!exactOrigin(u,"vidora.ac") || u.fragment != null) return null
        val m = mediaPath.matchEntire(u.path ?: "") ?: return null
        val (type,id,season,episode) = m.destructured
        if ((type == "tv") != season.isNotEmpty()) return null
        return VidoraIdentity(type,id,season.ifEmpty { null },episode.ifEmpty { null })
    }
    fun event(id:VidoraIdentity,event:JSONObject):CaptionEvent? {
        if (event.optString("type") != "PLAYER_EVENT") return null
        val d = event.optJSONObject("data") ?: return null
        if (d.optString("mediaType") != id.type || d.optString("tmdbId") != id.id ||
           (id.type == "tv" && (d.optString("season") != id.season || d.optString("episode") != id.episode))) return null
        val kind = d.optString("event")
        if (kind == "error") return CaptionEvent(kind,0.0)
        if (kind !in setOf("timeupdate","play","playing","pause","seeked","ended")) return null
        val time = d.optDouble("currentTime"); val duration = d.optDouble("duration")
        if (!time.isFinite() || !duration.isFinite() || duration !in 60.0..86400.0 ||
            time <= 0 || time > duration+1 || duration == 64.0 || abs(duration-64.084058)<0.0005) return null
        return CaptionEvent(kind,time)
    }
    fun validTrackUrl(url:String):Boolean {
        val u=runCatching { URI(url) }.getOrNull() ?: return false
        return exactOrigin(u,"silvrflix.devs.surf") && ticketPath.matches(u.rawPath ?: "") &&
            u.rawQuery == null && u.rawFragment == null
    }
    fun parseVtt(raw:String):List<CaptionCue> {
        require(raw.length <= 512*1024 && Regex("^WEBVTT(?:\\s|$)").containsMatchIn(raw)) {"Invalid WebVTT track"}
        fun seconds(v:String)=v.split(':').fold(0.0){ a,b -> a*60+b.toDouble() }
        val cues=raw.replace("\r\n","\n").replace('\r','\n').split(Regex("\\n\\s*\\n")).mapNotNull { block ->
            val lines=block.split('\n'); val i=lines.indexOfFirst { "-->" in it }
            if(i !in 0..1) return@mapNotNull null
            val match=cueTime.matchEntire(lines[i]) ?: return@mapNotNull null
            val start=seconds(match.groupValues[1]); val end=seconds(match.groupValues[2])
            if(start>=end || end>86400) return@mapNotNull null
            val text=lines.drop(i+1).joinToString("\n").replace(Regex("&(lt|gt|amp);")) {
                when(it.groupValues[1]) {"lt" -> "<"; "gt" -> ">"; else -> "&"}
            }.trim()
            if(text.isBlank()) null else CaptionCue(start,end,text)
        }.sortedWith(compareBy({it.start},{it.end}))
        require(cues.isNotEmpty()) {"No readable subtitle cues"}
        return cues
    }
    fun at(cues:List<CaptionCue>,time:Double):String = if(!time.isFinite() || time<0) "" else
        cues.asSequence().takeWhile {it.start<=time}.filter {it.end>time}.joinToString("\n"){it.text}
    fun clock(sample:CaptionSample?,now:Long):Double? {
        sample ?: return null
        val elapsed=((now-sample.at).coerceAtLeast(0))/1000.0
        if(sample.playing && elapsed>3) return null
        return sample.time+if(sample.playing) elapsed.coerceAtMost(2.0) else 0.0
    }
    fun delayed(time:Double,delay:Double):Double=time-(if(delay.isFinite())delay.coerceIn(-30.0,30.0) else 0.0)
}
