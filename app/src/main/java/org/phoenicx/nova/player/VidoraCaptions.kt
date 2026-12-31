package org.phoenicx.nova.player

import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.phoenicx.nova.NovaApp
import org.json.JSONObject

/** The native app's host captions are independent of provider fullscreen and SyncPlay. */
internal class VidoraCaptions(
    private val activity: WebPlaybackActivity,
    private val root:FrameLayout,
    private val profile:String,
    private val itemId:String,
    private val identity:VidoraIdentity,
    private val onState:(Boolean)->Unit,
) {
    private val prefs=activity.getSharedPreferences("silvrflix_cc",0)
    private val base="cc:$profile:"
    private val api=SharedCaptionApi(profile)
    private var track:CaptionTrack?=null
    private var job:Job?=null
    private var sample:CaptionSample?=null
    private var status="Waiting for cached subtitles"
    private var disposed=false
    private var styleDirty=true
    private var enabled=false
    private var requested=false
    private var panel:AlertDialog?=null
    private var pane=0
    private var refresh: (()->Unit)?=null
    private var variant=prefs.getString(base+"variant:"+itemId,"primary") ?: "primary"
    private var delay=prefs.getFloat(base+"delay:"+itemId+":"+variant,0f).toDouble().coerceIn(-30.0,30.0)
    private val density=activity.resources.displayMetrics.density
    private fun dp(v:Float)=(v*density+.5f).toInt()
    private fun number(key:String,default:Int,min:Int,max:Int)=prefs.getInt(base+key,default).coerceIn(min,max)
    private fun choice(key:String,default:String,options:List<String>)=prefs.getString(base+key,default)?.takeIf {it in options} ?: default
    private fun set(key:String,value:Int) { prefs.edit().putInt(base+key,value).apply();styleDirty=true;render() }
    private fun set(key:String,value:String) { prefs.edit().putString(base+key,value).apply();styleDirty=true;render() }
    private fun rounded(color:Int,radius:Float=12f)=GradientDrawable().apply {setColor(color);cornerRadius=dp(radius).toFloat()}
    private val caption=TextView(activity).apply {
        gravity=Gravity.CENTER; includeFontPadding=false; setPadding(dp(7f),dp(3f),dp(7f),dp(3f))
        visibility=View.GONE;isClickable=false;isFocusable=false;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val tick=object:Runnable {
        override fun run() { if(!disposed) {render(); root.postDelayed(this,100L)} }
    }
    init {
        root.addView(caption,FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        root.post(tick)
        val pref=prefs.getString(base+"enabled",null)
        if(pref!="off") prepare(cacheOnly=pref!="on" || variant!="primary", desired=variant.takeIf {it=="primary" || Regex("[a-f0-9]{32}").matches(it)} ?: "primary")
    }
    fun event(event:JSONObject) {
        if(disposed)return
        val e=VidoraCaptionCore.event(identity,event) ?: return
        if(e.kind=="error" || e.kind=="ended"){clearClock();return}
        val playing=when(e.kind) {"pause" -> false; "seeked" -> sample?.playing ?: false; else -> true}
        sample=CaptionSample(e.time,SystemClock.elapsedRealtime(),playing)
        render()
    }
    fun measured(ms:Long,paused:Boolean,ended:Boolean=false) {
        if(disposed)return
        if(ended || ms<0){clearClock();return}
        sample=CaptionSample(ms/1000.0,SystemClock.elapsedRealtime(),!paused);render()
    }
    fun clearClock(){sample=null;caption.visibility=View.GONE}
    fun raise() { if(caption.visibility==View.VISIBLE && root.indexOfChild(caption)!=root.childCount-1) caption.bringToFront() }
    fun close() {
        disposed=true;job?.cancel();panel?.dismiss();root.removeCallbacks(tick);root.removeView(caption);refresh=null;onState(false)
    }
    private fun prepare(cacheOnly:Boolean,desired:String="primary",alternate:Boolean=false) {
        if(disposed || requested)return
        requested=true;status=if(alternate)"Searching for another English subtitle…" else "Loading subtitles…";refresh?.invoke()
        job=activity.lifecycleScope.launch {
            try {
                val result=api.prepare(itemId,cacheOnly,desired,alternate)
                if(disposed || NovaApp.instance.prefs.activeKey!=profile)return@launch
                track=result;variant=result.selected
                delay=prefs.getFloat(base+"delay:"+itemId+":"+variant,0f).toDouble().coerceIn(-30.0,30.0)
                prefs.edit().putString(base+"variant:"+itemId,variant).apply()
                status="Selected: "+(result.variants.firstOrNull {it.id==variant}?.label ?: "English")
                enable(true,!cacheOnly)
            } catch(e:CancellationException){throw e}
            catch(e:Exception) { if(!disposed)status=e.message?.take(220) ?: "Subtitle unavailable. Try again." }
            finally {requested=false;if(!disposed)refresh?.invoke()}
        }
    }
    private fun enable(v:Boolean,remember:Boolean=true) {
        enabled=v
        if(remember)prefs.edit().putString(base+"enabled",if(v)"on" else "off").apply()
        onState(v);render()
    }
    private fun opacity(color:Int,percent:Int)=Color.argb((percent*255/100).coerceIn(0,255),Color.red(color),Color.green(color),Color.blue(color))
    private fun color(name:String)=when(name){"White"->Color.WHITE;"Yellow"->0xffffe650.toInt();"Sky blue"->0xff96daff.toInt();"Navy"->0xff061328.toInt();else->Color.BLACK}
    private fun style(view:TextView,size:Float) {
        view.textSize=size*number("size",100,65,180)/100f
        val font=when(choice("font","Sans-serif",listOf("Sans-serif","Serif","Monospace"))){"Serif"->Typeface.SERIF;"Monospace"->Typeface.MONOSPACE;else->Typeface.SANS_SERIF}
        view.typeface=Typeface.create(font,if(choice("weight","Bold",listOf("Regular","Bold"))=="Bold")Typeface.BOLD else Typeface.NORMAL)
        view.setTextColor(opacity(color(choice("textColor","White",listOf("White","Yellow","Sky blue","Black"))),number("textOpacity",100,50,100)))
        view.background=rounded(opacity(color(choice("backgroundColor","Black",listOf("Black","Navy","White"))),number("backgroundOpacity",79,0,100)),4f)
        when(choice("edge","Shadow",listOf("None","Shadow","Outline"))) {
            "None"->view.setShadowLayer(0f,0f,0f,Color.TRANSPARENT)
            "Outline"->view.setShadowLayer(dp(2f).toFloat(),0f,0f,Color.BLACK)
            else->view.setShadowLayer(dp(2f).toFloat(),0f,dp(1f).toFloat(),Color.BLACK)
        }
    }
    private var oldHeight=0
    private var oldWidth=0
    private var oldPosition=-1
    private fun render() {
        if(disposed || NovaApp.instance.prefs.activeKey!=profile || !enabled || !activity.hasWindowFocus() && panel==null) {caption.visibility=View.GONE;return}
        val time=VidoraCaptionCore.clock(sample,SystemClock.elapsedRealtime())
        val cue=if(time==null)"" else VidoraCaptionCore.at(track?.cues.orEmpty(),VidoraCaptionCore.delayed(time,delay))
        if(cue.isBlank()){caption.visibility=View.GONE;return}
        if(caption.text.toString()!=cue)caption.text=cue
        val w=root.width;val h=root.height
        val pos=number("position",15,4,40)
        if(w!=oldWidth || h!=oldHeight || pos!=oldPosition) {
            oldWidth=w;oldHeight=h;oldPosition=pos;styleDirty=true
            caption.maxWidth=(w*.88f).toInt().coerceAtLeast(dp(60f))
            val lp=caption.layoutParams as FrameLayout.LayoutParams
            lp.bottomMargin=(h*pos/100f).toInt();caption.layoutParams=lp
        }
        if(styleDirty) {style(caption,(w/density*.034f).coerceIn(14f,34f));styleDirty=false}
        caption.visibility=View.VISIBLE;raise()
    }
    private fun label(text:String,bold:Boolean=false)=TextView(activity).apply {
        this.text=text;setTextColor(0xfff2f4f9.toInt());textSize=14f
        if(bold)setTypeface(typeface,Typeface.BOLD);setPadding(dp(5f),dp(6f),dp(5f),dp(6f))
    }
    private fun btn(text:String,onClick:()->Unit)=Button(activity).apply {
        this.text=text;isAllCaps=false;setTextColor(Color.WHITE);textSize=14f;minHeight=dp(44f)
        setOnClickListener{onClick()}
    }
    fun showSettings() {
        if(disposed || panel?.isShowing==true)return
        val shell=LinearLayout(activity).apply {orientation=LinearLayout.VERTICAL;setPadding(dp(14f),dp(8f),dp(14f),dp(10f));setBackgroundColor(0xff202127.toInt())}
        val tabs=LinearLayout(activity).apply {orientation=LinearLayout.HORIZONTAL}
        val content=LinearLayout(activity).apply {orientation=LinearLayout.VERTICAL}
        val scroll=ScrollView(activity).apply {isFillViewport=false;addView(content)}
        shell.addView(tabs);shell.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        val dialog=AlertDialog.Builder(activity).setTitle("Subtitles").setView(shell).setPositiveButton("Done",null).create()
        panel=dialog
        fun draw() {
            content.removeAllViews();tabs.removeAllViews()
            for((i,name) in listOf("Tracks","Timing","Appearance").withIndex()) {
                tabs.addView(btn(name){pane=i;scroll.scrollTo(0,0);draw()}.apply {isSelected=pane==i;alpha=if(pane==i)1f else .72f},LinearLayout.LayoutParams(0,-2,1f))
            }
            fun action(name:String,enabled:Boolean=true,run:()->Unit){content.addView(btn(name,run).apply{isEnabled=enabled},LinearLayout.LayoutParams(-1,-2))}
            fun pick(label:String,key:String,default:String,values:List<String>,preview:TextView) {
                action("$label: "+choice(key,default,values)) {
                    AlertDialog.Builder(activity).setTitle(label).setSingleChoiceItems(values.toTypedArray(),values.indexOf(choice(key,default,values))){d,i ->
                        set(key,values[i]);d.dismiss();draw()
                    }.setNegativeButton("Cancel",null).show()
                }
            }
            fun slider(label:String,key:String,default:Int,min:Int,max:Int,step:Int,preview:TextView,suffix:String="%") {
                val value=this@VidoraCaptions.label("$label: ${number(key,default,min,max)}$suffix",true);content.addView(value)
                content.addView(SeekBar(activity).apply {
                    this.max=(max-min)/step;progress=(number(key,default,min,max)-min)/step
                    contentDescription=label
                    setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener {
                        override fun onStartTrackingTouch(s:SeekBar){}
                        override fun onStopTrackingTouch(s:SeekBar){}
                        override fun onProgressChanged(s:SeekBar,p:Int,fromUser:Boolean){if(fromUser){
                            val n=min+p*step;value.text="$label: $n$suffix";set(key,n);style(preview,18f)
                        }}
                    })
                })
            }
            when(pane){
                0->{
                    action("Silvrflix captions: "+if(enabled)"On" else "Off",!requested) {
                        if(track!=null){enable(!enabled);draw()}else prepare(false)
                    }
                    val variants=track?.variants.orEmpty()
                    action("English track: "+(variants.firstOrNull{it.id==variant}?.label?.take(42) ?: "Not loaded"),!requested && variants.isNotEmpty()) {
                        AlertDialog.Builder(activity).setTitle("English track").setSingleChoiceItems(variants.map{it.label}.toTypedArray(),variants.indexOfFirst{it.id==variant}){d,i ->
                            d.dismiss();if(variants[i].id!=variant)prepare(true,variants[i].id)
                        }.setNegativeButton("Cancel",null).show()
                    }
                    action("Find another subtitle",!requested){prepare(false,alternate=track!=null)}
                    content.addView(label(status));content.addView(label("Turn off Vidora's own captions to avoid duplicates. Cached tracks are shared by eligible accounts."))
                }
                1->{
                    content.addView(label("Subtitle delay: "+String.format(java.util.Locale.US,"%+.1fs",delay),true))
                    fun shift(value:Double){delay=value.coerceIn(-30.0,30.0);prefs.edit().putFloat(base+"delay:"+itemId+":"+variant,delay.toFloat()).apply();render();draw()}
                    action("Earlier −0.5s"){shift(delay-.5)}
                    action("Later +0.5s"){shift(delay+.5)}
                    action("Reset timing"){shift(0.0)}
                    content.addView(label("Positive delay displays captions later. Timing is remembered per episode and track."))
                }
                else->{
                    val preview=label("Sample subtitles").apply{gravity=Gravity.CENTER}
                    style(preview,18f);content.addView(preview)
                    slider("Font size","size",100,65,180,5,preview)
                    pick("Font","font","Sans-serif",listOf("Sans-serif","Serif","Monospace"),preview)
                    pick("Weight","weight","Bold",listOf("Regular","Bold"),preview)
                    pick("Text color","textColor","White",listOf("White","Yellow","Sky blue","Black"),preview)
                    slider("Text opacity","textOpacity",100,50,100,5,preview)
                    pick("Background","backgroundColor","Black",listOf("Black","Navy","White"),preview)
                    slider("Background opacity","backgroundOpacity",79,0,100,5,preview)
                    pick("Text edge","edge","Shadow",listOf("None","Shadow","Outline"),preview)
                    slider("Height from bottom","position",15,4,40,1,preview)
                    action("Reset appearance"){val edit=prefs.edit();for(key in listOf("size","font","weight","textColor","textOpacity","backgroundColor","backgroundOpacity","edge","position"))edit.remove(base+key);edit.apply();styleDirty=true;render();draw()}
                }
            }
        }
        refresh={if(dialog.isShowing)draw()}
        dialog.setOnDismissListener{panel=null;refresh=null}
        draw();dialog.show()
        val dm=activity.resources.displayMetrics
        dialog.window?.setLayout(dm.widthPixels.coerceAtMost(dp(460f))-dp(12f),(dm.heightPixels*.82f).toInt())
        dialog.window?.setBackgroundDrawable(rounded(0xff202127.toInt()))
    }
}
