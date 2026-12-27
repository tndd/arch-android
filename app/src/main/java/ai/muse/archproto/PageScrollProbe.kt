package ai.muse.archproto

import java.util.Locale

/** Inspect the vertical scroll chain under a touch, then re-read that chain. */
internal object PageScrollProbe {
    const val FLAG_CAN_SCROLL_UP = 1
    const val FLAG_CAN_SCROLL_DOWN = 2
    // Potential inner ownership (including an initially empty overflow-auto list).
    const val FLAG_HAS_INNER_SCROLLER = 4
    // At least one real inner vertical scroller, with a positive scroll range.
    const val FLAG_HAS_INNER_RANGE = 8
    // Framed or script-owned touch is never a root pull-to-refresh candidate.
    const val FLAG_NONROOT_CONTEXT = 16

    data class Snapshot(
        val mask: Int,
        val position: Double,
        val remainingUp: Double = 0.0,
        val remainingDown: Double = 0.0
    ) {
        fun remaining(direction: Int): Double =
            if (direction == FLAG_CAN_SCROLL_UP) remainingUp else remainingDown
    }

    private const val KEY = "__arch_scroll_probe_v2"

    /** Stateless form used for diagnostics and WebView fixture assertions. */
    fun buildProbeJs(normX: Float, normY: Float): String =
        buildJs(normX, normY, gestureId = null)

    fun buildStartJs(normX: Float, normY: Float, gestureId: Long): String =
        buildJs(normX, normY, gestureId)

    // Only this short closure invocation crosses the WebView bridge after DOWN.
    // The captured document-local closure owns no timer or event listener.
    fun buildUpdateJs(gestureId: Long): String =
        "(function(){try{var s=window['$KEY'];return s&&s.id===$gestureId&&typeof s.read==='function'?s.read():null;}catch(e){return null;}})()"

    fun buildClearJs(gestureId: Long): String =
        "(function(){try{var s=window['$KEY'];if(s&&s.id===$gestureId)delete window['$KEY'];}catch(e){}})()"

    private fun buildJs(normX: Float, normY: Float, gestureId: Long?): String {
        val nx = String.format(Locale.US, "%.4f", normX.coerceIn(0f, 1f))
        val ny = String.format(Locale.US, "%.4f", normY.coerceIn(0f, 1f))
        val token = gestureId?.toString() ?: "null"
        return """
            (function(){
              try{
                var id=$token,key='$KEY',state=null;
                function unambiguousViewport(win){
                  if(!win) return false;
                  var vv=win.visualViewport;
                  return !vv||(Math.abs(vv.width-win.innerWidth)<=2&&
                    Math.abs(vv.height-win.innerHeight)<=2&&
                    Math.abs(vv.offsetLeft)<=1&&Math.abs(vv.offsetTop)<=1);
                }
                function captureChain(doc,x,y,depth){
                  if(depth>12||!unambiguousViewport(doc.defaultView)) return false;
                  var el=doc.elementFromPoint(x,y);
                  if(!el) return false;
                  while(el.shadowRoot){
                    var child=el.shadowRoot.elementFromPoint(x,y);
                    if(!child||child===el) return false;
                    el=child;
                  }
                  // A hit on a childless custom host can be a closed shadow.
                  // Ordinary custom-element ancestors of a light-DOM hit are
                  // just wrappers; their tag names alone do not hide the root.
                  if(el.localName&&el.localName.indexOf('-')>=0&&!el.shadowRoot&&el.childElementCount===0)
                    return false;
                  if(el.localName==='iframe'||el.localName==='frame'){
                    // Access only same-origin documents exposed by the browser.
                    var frameDoc=el.contentDocument;
                    if(!frameDoc) return false;
                    var rect=el.getBoundingClientRect();
                    // Avoid guessing coordinates through a scaled/rotated frame.
                    if(doc.defaultView.getComputedStyle(el).transform!=='none'||
                       Math.abs(rect.width-el.offsetWidth)>2||Math.abs(rect.height-el.offsetHeight)>2)
                      return false;
                    var frameX=x-rect.left-el.clientLeft,frameY=y-rect.top-el.clientTop;
                    if(frameX<0||frameY<0||frameX>=el.clientWidth||frameY>=el.clientHeight)
                      return false;
                    state.frames.push({el:el,doc:frameDoc});
                    if(!captureChain(frameDoc,frameX,frameY,depth+1)) return false;
                  }
                  var root=doc.scrollingElement||doc.documentElement;
                  while(el&&el!==root&&el!==doc.documentElement){
                    state.nodes.push({el:el,doc:doc,root:false,topRoot:false});
                    if(el.assignedSlot) el=el.assignedSlot;
                    else if(el.parentElement) el=el.parentElement;
                    else {
                      var rn=el.getRootNode?el.getRootNode():null;
                      el=rn&&rn.host?rn.host:null;
                    }
                  }
                  if(root) state.nodes.push({el:root,doc:doc,root:true,topRoot:doc===document});
                  return !!root;
                }
                state={id:id,nodes:[],frames:[]};
                var w=window.innerWidth||1,h=window.innerHeight||1;
                var x=Math.min(w-1,Math.round($nx*w)),y=Math.min(h-1,Math.round($ny*h));
                if(!captureChain(document,x,y,0)){
                  if(id!==null)delete window[key];
                  return null;
                }
                function read(){
                for(var f=0;f<state.frames.length;f++){
                  var frame=state.frames[f];
                  if(!frame.el.isConnected||frame.el.contentDocument!==frame.doc) return null;
                }
                var up=0,down=0,inner=state.frames.length?4:0,innerRange=0,pos=0,customTouch=false,hasRange=false;
                var remainingUp=0,remainingDown=0;
                var styles=[];
                // Script-owned touch gestures must never be mistaken for a root
                // refresh. A measurable overflow-hidden scrollTop can still be
                // tracked as a passive inner edge instead of being discarded.
                for(var i=0;i<state.nodes.length;i++){
                  var n=state.nodes[i],el=n.el;
                  if(!el.isConnected||el.ownerDocument!==n.doc||
                     !unambiguousViewport(n.doc.defaultView)) return null;
                  var st=n.doc.defaultView.getComputedStyle(el);
                  styles.push(st);
                  var ta=st.touchAction||'';
                  if(ta==='none'||ta==='pan-x'||ta==='pan-left'||ta==='pan-right') customTouch=true;
                }
                if(customTouch) inner=4;
                // Nearest scroller first, then the ancestors it can chain to.
                for(var i=0;i<state.nodes.length;i++){
                  var n=state.nodes[i],el=n.el,st=styles[i],oy=st.overflowY;
                  var range=Math.max(0,el.scrollHeight-el.clientHeight);
                  var styled=oy==='auto'||oy==='scroll'||oy==='overlay';
                  var scrollable=styled||(n.root&&oy!=='hidden'&&oy!=='clip')||
                    (customTouch&&oy==='hidden');
                  if(!n.topRoot&&(styled||n.root)) inner=4;
                  if(scrollable&&range>2){
                    hasRange=true;
                    if(!n.topRoot) {inner=4;innerRange=8;}
                    var top=el.scrollTop,min=0,max=range;
                    if(st.flexDirection==='column-reverse'){min=-range;max=0;}
                    if(top>min+1){up=1;remainingUp+=top-min;}
                    if(top<max-2){down=2;remainingDown+=max-top;}
                    pos+=top;
                    // The page can stop chaining to ancestors. This determines
                    // which edge the gesture reached, not ownership of its touch.
                    if(st.overscrollBehaviorY==='contain'||st.overscrollBehaviorY==='none') break;
                  }
                }
                if(customTouch&&!hasRange) return null;
                var context=state.frames.length||customTouch?16:0;
                var mask=up|down|inner|innerRange|context;
                return id===null?mask:[mask,pos,remainingUp,remainingDown];
                }
                state.read=read;
                if(id!==null)window[key]=state;
                return read();
              }catch(e){return null;}
            })();
        """.trimIndent()
    }

    fun parseMask(rawResult: String?): Int? =
        rawResult?.trim()?.trim('"')?.toIntOrNull()?.takeIf { it in 0..31 }

    fun parseSnapshot(rawResult: String?): Snapshot? {
        val raw = rawResult?.trim() ?: return null
        if (!raw.startsWith("[") || !raw.endsWith("]")) return null
        val parts = raw.substring(1, raw.length - 1).split(',')
        if (parts.size != 4) return null
        val mask = parseMask(parts[0]) ?: return null
        val position = parts[1].trim().toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
        val up = parts[2].trim().toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 } ?: return null
        val down = parts[3].trim().toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 } ?: return null
        return Snapshot(mask, position, up, down)
    }

    fun isKnownRoot(mask: Int?): Boolean =
        mask != null && (mask and FLAG_HAS_INNER_SCROLLER) == 0

    fun hasInnerRange(mask: Int?): Boolean =
        mask != null && (mask and FLAG_HAS_INNER_RANGE) != 0

    fun isPotentialWrapperOnly(mask: Int?): Boolean =
        mask != null && (mask and FLAG_HAS_INNER_SCROLLER) != 0 &&
            (mask and (FLAG_HAS_INNER_RANGE or FLAG_NONROOT_CONTEXT)) == 0

    fun allowsOverscroll(mask: Int?, direction: Int): Boolean =
        mask != null && (mask and direction) == 0
}
