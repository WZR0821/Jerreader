package com.jerreader.android.reader

import android.content.Context
import android.graphics.Rect
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.webkit.WebView
import android.widget.FrameLayout
import org.json.JSONArray
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Readium still lays out and scrolls every spine item. Only a horizontal drag
 * on a reflowable, paged, vertical chapter is taken away from its free flinger.
 * A native selection, slow press or second pointer belongs to WebView.
 */
internal class VerticalPageContainer(
    context: Context,
    private val page: () -> WebView?,
    private val blocked: () -> Boolean,
    private val rtl: () -> Boolean,
    private val boundary: (Int) -> Unit
) : FrameLayout(context) {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var tracked: WebView? = null
    private var tracker: VelocityTracker? = null
    private var revision = 0
    private var dragId = 0
    private var consumed = false
    private var landOnLast = false
    var dragging = false
        private set

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            release()
            consumed = false
            if (!blocked()) tracked = page()
            if (tracked != null) {
                downX = e.x
                downY = e.y
                tracker = VelocityTracker.obtain()
            }
        }
        val web = tracked ?: return if (consumed) true else super.dispatchTouchEvent(e)
        tracker?.addMovement(e)
        val dx = e.x - downX
        val dy = e.y - downY
        val cancel = e.actionMasked == MotionEvent.ACTION_CANCEL || e.pointerCount != 1 || web !== page()
        if (!dragging) {
            if (cancel || blocked() || e.eventTime - e.downTime >= ViewConfiguration.getLongPressTimeout() ||
                abs(dy) > slop && abs(dy) >= abs(dx) || e.actionMasked == MotionEvent.ACTION_UP) {
                release()
                return super.dispatchTouchEvent(e)
            }
            if (e.actionMasked != MotionEvent.ACTION_MOVE || abs(dx) <= slop || abs(dx) < abs(dy) * 1.25f)
                return super.dispatchTouchEvent(e)
            landOnLast = false
            dragging = true
            consumed = true
            dragId++
            val stop = MotionEvent.obtain(e)
            stop.action = MotionEvent.ACTION_CANCEL
            super.dispatchTouchEvent(stop)
            stop.recycle()
            web.clipBounds = null
            web.evaluateJavascript(script("begin", dragId, 0.0), null)
        }
        if (cancel || e.actionMasked == MotionEvent.ACTION_UP) {
            tracker?.computeCurrentVelocity(1000)
            val speed = tracker?.xVelocity ?: 0f
            val step = if (cancel) 0 else pageDelta(dx, speed, web.width, resources.displayMetrics.density, rtl())
            release()
            if (web === page()) place(web, "release", step, dragId)
        } else {
            val fraction = (dx / web.width.coerceAtLeast(1)).coerceIn(-1f, 1f)
            web.evaluateJavascript("window.__jrPages?.drag($dragId,$fraction)", null)
        }
        return true
    }

    private fun release() {
        tracker?.recycle()
        tracker = null
        tracked = null
        dragging = false
    }

    fun reset() {
        revision++
        landOnLast = false
        release()
        removeCallbacks(align)
    }

    fun step(delta: Int): Boolean {
        val web = page() ?: return false
        if (!dragging) {
            landOnLast = false
            place(web, "step", delta)
        }
        return true
    }

    private val align = Runnable {
        if (!dragging && !blocked()) page()?.let { place(it, if (landOnLast) "last" else "align", 0) }
    }

    fun alignSoon() {
        removeCallbacks(align)
        postDelayed(align, 240)
    }

    fun changedResource(fromEnd: Boolean) {
        // Wait for the new chapter's visible WebView. A later jump, change of
        // settings or touch invalidates an outstanding last-page placement.
        reset()
        landOnLast = fromEnd
        alignSoon()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw || h != oldh) alignSoon()
    }

    override fun onDetachedFromWindow() {
        reset()
        super.onDetachedFromWindow()
    }

    // Only clip the incomplete column at either edge. The text, anchor IDs,
    // WebView dimensions and Readium's progression scale remain unchanged.
    private fun place(web: WebView, action: String, delta: Int, id: Int = 0) {
        val ticket = ++revision
        val resource = web.url
        web.evaluateJavascript(script(action, id, delta.toDouble())) { value ->
            if (ticket != revision || dragging || page() !== web || resource != web.url) return@evaluateJavascript
            val result = runCatching { JSONArray(value) }.getOrNull() ?: return@evaluateJavascript
            if (action == "last") landOnLast = false
            val edge = result.optInt(0)
            val left = result.optDouble(1, 0.0)
            val right = result.optDouble(2, 1.0)
            web.clipBounds = if (left >= 0 && right <= 1 && right > left && (left > 0 || right < 1))
                Rect((web.width * left).roundToInt(), 0, (web.width * right).roundToInt(), web.height) else null
            if (edge != 0 && edge == delta) boundary(edge)
        }
    }

    companion object {
        fun pageDelta(dx: Float, velocity: Float, width: Int, density: Float, rtl: Boolean): Int {
            if (width <= 0) return 0
            val committed = abs(dx) >= width * 0.33f ||
                (abs(dx) >= 18 * density && abs(velocity) >= 650 * density && dx * velocity > 0)
            return if (!committed) 0 else if ((dx > 0) == rtl) 1 else -1
        }

        // Chromium has no horizontal column-axis for vertical-rl. Measure text
        // rects in progression order, choose cuts between columns, and retain the
        // nominal cut as well as the actual (clamped) last scroll position.
        private fun script(action: String, id: Int, delta: Double) = """
            (() => {
              const body=document.body, root=document.scrollingElement;
              if (!body || !root || !innerWidth || document.readyState==='loading') return null;
              const style=getComputedStyle(body), mode=style.writingMode;
              if (!/^(vertical|sideways)/.test(mode)) return null;
              const sign=mode.endsWith('rl') ? -1 : 1, w=innerWidth, end=Math.max(0,root.scrollWidth-w);
              const here=()=>Math.max(0,Math.min(end,sign*scrollX));
              const move=x=>window.scrollTo({left:sign*x,top:scrollY,behavior:'instant'});
              const key=[location.href,mode,w,innerHeight,end,style.fontSize,style.lineHeight,style.fontFamily].join('|');
              let p=window.__jrPages;
              if (!p || p.key!==key) {
                const bands=[], pos=here();
                function add(r) {
                  if (r.width<1 || r.height<1 || r.width>w || r.bottom<=0 || r.top>=innerHeight) return;
                  const x=pos+(sign<0?w-r.right:r.left);
                  if (x+r.width>0 && x<w+end) bands.push([x,x+r.width]);
                }
                if (end>0) {
                  const walker=document.createTreeWalker(body,NodeFilter.SHOW_TEXT), range=document.createRange();
                  for(let n=walker.nextNode(), count=0;n && count++<30000;n=walker.nextNode()) {
                    if (!n.data.trim() || n.parentElement.closest('style,script,rt,rp')) continue;
                    range.selectNodeContents(n);
                    for(const r of range.getClientRects()) add(r);
                  }
                  for(const n of body.querySelectorAll('img,svg:not([aria-hidden]),ruby')) add(n.getBoundingClientRect());
                }
                bands.sort((a,b)=>a[0]-b[0]);
                const cols=[];
                for (const r of bands) {
                  const prev=cols[cols.length-1];
                  if (prev && r[0]<prev[1]-0.75 && r[1]-prev[0]<w*.5)
                    prev[1]=Math.max(prev[1],r[1]);
                  else cols.push(r.slice());
                }
                const cuts=[0];
                let i=0;
                while(cuts[cuts.length-1]<end-.5 && cuts.length<20000) {
                  const a=cuts[cuts.length-1], b=a+w;
                  while(i<cols.length && cols[i][1]<=b-.5) i++;
                  if(i===cols.length && cols.length && cols[i-1][1]<=b && end<=a+w) break;
                  let cut=b;
                  if(i<cols.length && cols[i][0]<b+1 && cols[i][0]>a+w*.45) {
                    const prev=i?cols[i-1][1]:a;
                    cut=Math.min(b,Math.max(cols[i][0]-4,(prev+cols[i][0])/2));
                  }
                  if (Math.min(end,cut)-a<1) break;
                  cuts.push(cut);
                }
                p=window.__jrPages={key,cuts,at:i=>Math.min(end,cuts[i]),active:null};
                p.nearest=()=>{
                  let at=0,x=here();
                  for(let k=1;k<cuts.length;k++) if(Math.abs(p.at(k)-x)<Math.abs(p.at(at)-x)) at=k;
                  return at;
                };
                p.drag=(id,dx)=>{
                  if(p.active!==id) return;
                  move(Math.max(0,Math.min(end,p.at(p.start)-sign*dx*w)));
                };
              }
              const action='$action', delta=$delta;
              if(action==='begin'){p.start=p.nearest();p.active=$id;return null}
              if(action==='release' && p.active!==$id) return null;
              const from=action==='release'?p.start:p.nearest();
              p.active=null;
              let index=action==='last'?p.cuts.length-1:from+delta;
              if(action==='align' && Math.abs(p.at(from)-here())>1 && p.at(from)>here()) index=Math.max(from-1,0);
              const edge=index<0?-1:index>=p.cuts.length?1:0;
              index=Math.max(0,Math.min(p.cuts.length-1,index));
              const at=p.at(index);
              if(Math.abs(here()-at)>.25) move(at);
              const first=Math.max(0,(p.cuts[index]-at)/w);
              const last=Math.min(1,((p.cuts[index+1]??(at+w))-at)/w);
              return sign<0?[edge,1-last,1-first,index,p.cuts.length]:[edge,first,last,index,p.cuts.length];
            })()
        """.trimIndent()
    }
}
