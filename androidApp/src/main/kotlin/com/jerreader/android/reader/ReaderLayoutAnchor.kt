package com.jerreader.android.reader

/** An in-process character position, without text or a reference to the reader.
 * A round trip through another layout must not take a new first sentence on
 * every switch. Reuse the old character only while it is still visible. */
internal object ReaderLayoutAnchor {
    private data class Position(val bookId: String, val href: String, val offset: Int)
    private var last: Position? = null

    fun remember(bookId: String, href: String, offset: Int) {
        last = if (offset >= 0) Position(bookId, href, offset) else null
    }

    fun script(bookId: String, href: String, pagedVertical: Boolean): String {
        val saved = last?.takeIf { it.bookId == bookId && it.href == href }?.offset ?: -1
        return """
            (() => {
              const body=document.body;
              if (!body || document.readyState==='loading' || !innerWidth || !innerHeight) return null;
              const range=document.createRange();
              let left=0,right=innerWidth;
              const p=$pagedVertical && window.__jrPages;
              if(p && Number.isInteger(p.index) && Math.abs(p.at(p.index)-Math.abs(scrollX))<1) {
                const at=p.at(p.index);
                const start=Math.max(0,p.cuts[p.index]-at);
                const end=Math.min(innerWidth,(p.cuts[p.index+1]??(at+innerWidth))-at);
                const rtl=getComputedStyle(body).writingMode.endsWith('rl');
                left=rtl?innerWidth-end:start;
                right=rtl?innerWidth-start:end;
              }
              const visible=r=>r.width>0 && r.height>0 && r.left>=left-0.5 && r.right<=right+0.5 &&
                r.top>=-0.5 && r.bottom<=innerHeight+0.5;
              function locate(wanted) {
                const walker=document.createTreeWalker(body,NodeFilter.SHOW_TEXT);
                let before='',after='',base=0,offset=-1;
                for(let n=walker.nextNode(),i=0;n && i++<30000;n=walker.nextNode()) {
                  if(!n.data.trim() || n.parentElement.closest('script,style,rt,rp,[hidden]')) continue;
                  if(offset<0) {
                    let lo=0,hi=n.length;
                    if(wanted<0) range.selectNodeContents(n);
                    if(wanted>=0 ? wanted>=base+n.length : ![...range.getClientRects()].some(visible)) {
                      before=(before+n.data.slice(-48)).slice(-48);
                      base+=n.length;
                      continue;
                    }
                    if(wanted>=0) {
                      lo=wanted-base;
                      range.setStart(n,lo);
                      range.setEnd(n,lo+(n.data.codePointAt(lo)>65535?2:1));
                      if(!visible(range.getBoundingClientRect())) return null;
                    } else {
                      // A paragraph may start several pages before the viewport.
                      while(hi-lo>1) {
                        const mid=(lo+hi)>>>1;
                        range.setStart(n,lo);range.setEnd(n,mid);
                        if([...range.getClientRects()].some(visible)) hi=mid;
                        else lo=mid;
                      }
                    }
                    if(lo && n.data.charCodeAt(lo)>=0xdc00 && n.data.charCodeAt(lo)<=0xdfff) lo--;
                    before=(before+n.data.slice(Math.max(0,lo-48),lo)).slice(-48);
                    after=n.data.slice(lo,lo+100);
                    offset=base+lo;
                  } else after+=n.data.slice(0,100);
                  if(after.length>=96) break;
                }
                if(offset<0) return null;
                const chars=Array.from(after);
                return [before,chars.slice(0,32).join(''),chars.slice(32,64).join(''),offset];
              }
              // Prefer the explicit search target to the first visible character.
              // locate also checks the current clip, so a turn cannot pull us back.
              if(Number.isInteger(p?.quoteOffset)) {
                const target=locate(p.quoteOffset);
                if(target) return target;
              }
              const wanted=$saved;
              return (wanted>=0 && locate(wanted)) || locate(-1);
            })()
        """.trimIndent()
    }
}
