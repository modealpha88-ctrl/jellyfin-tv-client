package org.phoenicx.nova.player

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.PopupWindow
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
    private val identity:VidoraIdentity?,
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
    private var panel:PopupWindow?=null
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
        val e=VidoraCaptionCore.event(identity ?: return,event) ?: return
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
        this.text=text;setTextColor(0xfff2f4f9.toInt());textSize=13f
        if(bold)setTypeface(typeface,Typeface.BOLD);setPadding(dp(4f),dp(5f),dp(4f),dp(5f))
    }
    private fun buttonBackground()=StateListDrawable().apply {
        addState(intArrayOf(-android.R.attr.state_enabled),rounded(0xff24242a.toInt(),8f))
        addState(intArrayOf(android.R.attr.state_focused),GradientDrawable().apply {
            setColor(0xff36546a.toInt());cornerRadius=dp(8f).toFloat();setStroke(dp(2f),0xff9edbff.toInt())
        })
        addState(intArrayOf(android.R.attr.state_pressed),rounded(0xff37495a.toInt(),8f))
        addState(intArrayOf(android.R.attr.state_selected),rounded(0xff343941.toInt(),8f))
        addState(intArrayOf(),rounded(0xff29292f.toInt(),8f))
    }
    private fun btn(text:String,onClick:()->Unit)=Button(activity).apply {
        this.text=text;isAllCaps=false;setTextColor(Color.WHITE);textSize=13f
        minHeight=dp(40f);minimumHeight=dp(40f);minWidth=0;minimumWidth=0
        setPadding(dp(10f),dp(4f),dp(10f),dp(4f));background=buttonBackground()
        stateListAnimator=null;setOnClickListener{onClick()}
        isFocusable=true
    }
    fun showSettings() {
        if(disposed || panel?.isShowing==true || root.width<=0 || root.height<=0)return
        val shell=LinearLayout(activity).apply {
            orientation=LinearLayout.VERTICAL;setPadding(dp(10f),dp(8f),dp(10f),dp(10f))
            background=GradientDrawable().apply {setColor(0xf8202025.toInt());cornerRadius=dp(16f).toFloat();setStroke(dp(1f),0xff424249.toInt())}
        }
        val heading=LinearLayout(activity).apply {orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
        heading.addView(label("Subtitles",true).apply{textSize=16f},LinearLayout.LayoutParams(0,-2,1f))
        heading.addView(btn("×"){panel?.dismiss()}.apply{contentDescription="Close subtitle settings";textSize=18f},LinearLayout.LayoutParams(dp(40f),dp(40f)))
        val tabs=LinearLayout(activity).apply {
            orientation=LinearLayout.HORIZONTAL;background=rounded(0xff121216.toInt(),10f)
            setPadding(dp(3f),dp(3f),dp(3f),dp(3f))
        }
        val content=LinearLayout(activity).apply {orientation=LinearLayout.VERTICAL;setPadding(0,dp(5f),0,dp(8f))}
        val scroll=ScrollView(activity).apply {
            isFillViewport=false;isVerticalScrollBarEnabled=true;isScrollbarFadingEnabled=false
            addView(content)
        }
        shell.addView(heading);shell.addView(tabs,LinearLayout.LayoutParams(-1,-2))
        shell.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        // The player keeps its full viewport and the CC panel occupies only a corner.
        val width=(root.width-dp(16f)).coerceAtMost(dp(340f)).coerceAtLeast(dp(200f))
        val height=(root.height-dp(60f)).coerceAtMost(dp(370f)).coerceAtLeast(dp(140f))
        val popup=PopupWindow(shell,width,height,true).apply {
            setBackgroundDrawable(rounded(Color.TRANSPARENT));isOutsideTouchable=true
            elevation=dp(12f).toFloat();inputMethodMode=PopupWindow.INPUT_METHOD_NOT_NEEDED
            isClippingEnabled=true
        }
        panel=popup
        fun draw() {
            val focused=(shell.findFocus() as? Button)?.text?.toString()
            content.removeAllViews();tabs.removeAllViews()
            for((i,name) in listOf("Tracks","Timing","Appearance").withIndex()) {
                tabs.addView(btn(name){pane=i;scroll.scrollTo(0,0);draw()}.apply {
                    isSelected=pane==i;setTextColor(if(pane==i)0xffb6e2ff.toInt() else Color.WHITE);textSize=12f
                    setPadding(dp(3f),dp(4f),dp(3f),dp(4f))
                },LinearLayout.LayoutParams(0,-2,1f).apply{marginEnd=if(i<2)dp(3f) else 0})
            }
            fun action(name:String,enabled:Boolean=true,run:()->Unit) {
                content.addView(btn(name,run).apply{isEnabled=enabled;alpha=if(enabled)1f else .55f;gravity=Gravity.CENTER_VERTICAL or Gravity.START},LinearLayout.LayoutParams(-1,-2).apply {topMargin=dp(5f)})
            }
            fun options(title:String,values:List<String>,selected:Int,onSelect:(Int)->Unit) {
                content.removeAllViews();scroll.scrollTo(0,0)
                action("‹  $title"){draw()}
                values.forEachIndexed {i,value -> action((if(i==selected)"✓  " else "")+value){onSelect(i);draw()} }
                content.getChildAt((selected+1).coerceAtLeast(0))?.requestFocus()
            }
            fun pick(label:String,key:String,default:String,values:List<String>) {
                val selected=choice(key,default,values)
                action("$label: $selected  ›") {options(label,values,values.indexOf(selected)){i->set(key,values[i])}}
            }
            fun slider(label:String,key:String,default:Int,min:Int,max:Int,step:Int,preview:TextView,suffix:String="%") {
                val value=this@VidoraCaptions.label("$label: ${number(key,default,min,max)}$suffix",true);content.addView(value)
                content.addView(SeekBar(activity).apply {
                    this.max=(max-min)/step;progress=(number(key,default,min,max)-min)/step
                    contentDescription=label;progressTintList=android.content.res.ColorStateList.valueOf(0xff9edbff.toInt())
                    thumbTintList=android.content.res.ColorStateList.valueOf(0xff9edbff.toInt())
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
                    val row=LinearLayout(activity).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
                    row.addView(label("Silvrflix captions",true),LinearLayout.LayoutParams(0,-2,1f))
                    row.addView(btn(if(enabled)"On" else "Off"){if(track!=null){enable(!enabled);draw()}else prepare(false)}.apply{
                        isEnabled=!requested;isSelected=enabled;if(enabled)setTextColor(0xff9edbff.toInt())
                    })
                    content.addView(row)
                    val variants=track?.variants.orEmpty()
                    action("English track: "+(variants.firstOrNull{it.id==variant}?.label?.take(36) ?: "Not loaded")+"  ›",!requested && variants.isNotEmpty()) {
                        options("English track",variants.map{it.label},variants.indexOfFirst{it.id==variant}){i->if(variants[i].id!=variant)prepare(true,variants[i].id)}
                    }
                    action("Find another subtitle",!requested){prepare(false,alternate=track!=null)}
                    content.addView(label(status).apply{setTextColor(0xffb9b9c1.toInt());background=rounded(0xff19191e.toInt(),6f)})
                    content.addView(label("Turn off Vidora’s own captions to avoid duplicates.").apply{setTextColor(0xffb9b9c1.toInt())})
                }
                1->{
                    content.addView(label("Subtitle delay: "+String.format(java.util.Locale.US,"%+.1fs",delay),true))
                    fun shift(value:Double){delay=value.coerceIn(-30.0,30.0);prefs.edit().putFloat(base+"delay:"+itemId+":"+variant,delay.toFloat()).apply();render();draw()}
                    val shifts=LinearLayout(activity).apply{orientation=LinearLayout.HORIZONTAL}
                    shifts.addView(btn("−0.5s"){shift(delay-.5)},LinearLayout.LayoutParams(0,-2,1f).apply{marginEnd=dp(4f)})
                    shifts.addView(btn("+0.5s"){shift(delay+.5)},LinearLayout.LayoutParams(0,-2,1f))
                    content.addView(shifts)
                    action("Reset timing"){shift(0.0)}
                    content.addView(label("Positive delay displays captions later. Timing is remembered per episode and track."))
                }
                else->{
                    val preview=label("Sample subtitles").apply{gravity=Gravity.CENTER}
                    style(preview,18f);content.addView(preview)
                    slider("Font size","size",100,65,180,5,preview)
                    pick("Font","font","Sans-serif",listOf("Sans-serif","Serif","Monospace"))
                    pick("Weight","weight","Bold",listOf("Regular","Bold"))
                    pick("Text color","textColor","White",listOf("White","Yellow","Sky blue","Black"))
                    slider("Text opacity","textOpacity",100,50,100,5,preview)
                    pick("Background","backgroundColor","Black",listOf("Black","Navy","White"))
                    slider("Background opacity","backgroundOpacity",79,0,100,5,preview)
                    pick("Text edge","edge","Shadow",listOf("None","Shadow","Outline"))
                    slider("Height from bottom","position",15,4,40,1,preview)
                    action("Reset appearance"){val edit=prefs.edit();for(key in listOf("size","font","weight","textColor","textOpacity","backgroundColor","backgroundOpacity","edge","position"))edit.remove(base+key);edit.apply();styleDirty=true;render();draw()}
                }
            }
            if(focused!=null) {
                val buttons=(0 until content.childCount).map {content.getChildAt(it)}+
                    (0 until tabs.childCount).map {tabs.getChildAt(it)}
                (buttons.filterIsInstance<Button>().firstOrNull{it.text.toString()==focused} ?: tabs.getChildAt(pane))?.requestFocus()
            }
        }
        refresh={if(popup.isShowing)draw()}
        popup.setOnDismissListener{panel=null;refresh=null}
        draw()
        popup.showAtLocation(root,Gravity.TOP or Gravity.END,dp(8f),dp(52f))
        tabs.getChildAt(pane)?.requestFocus()
    }
}
