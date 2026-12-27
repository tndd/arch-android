package ai.muse.archproto

import java.util.Locale

/**
 * Scrollability at a touch location. The native WebView range describes the
 * document root, not the element (or frame) that owns a scrolling gesture.
 * Unknown/ambiguous hit tests are never evidence of a document edge.
 */
internal object PageScrollProbe {
    const val FLAG_CAN_SCROLL_UP = 1
    const val FLAG_CAN_SCROLL_DOWN = 2
    const val FLAG_HAS_INNER_SCROLLER = 4

    fun buildProbeJs(normX: Float, normY: Float): String {
        val nx = String.format(Locale.US, "%.4f", normX.coerceIn(0f, 1f))
        val ny = String.format(Locale.US, "%.4f", normY.coerceIn(0f, 1f))
        return """
            (function(){
              try{
                var w=window.innerWidth||1,h=window.innerHeight||1;
                var vv=window.visualViewport;
                // A zoomed/panned visual viewport cannot be hit-tested with layout ratios alone.
                if(vv&&(Math.abs(vv.width-w)>2||Math.abs(vv.height-h)>2||
                       Math.abs(vv.offsetLeft)>1||Math.abs(vv.offsetTop)>1)) return null;
                var x=Math.min(w-1,Math.round($nx*w));
                var y=Math.min(h-1,Math.round($ny*h));
                var el=document.elementFromPoint(x,y);
                if(!el) return null;
                // document.elementFromPoint returns a shadow host, not its child.
                while(el.shadowRoot){
                  var child=el.shadowRoot.elementFromPoint(x,y);
                  if(!child||child===el) return null;
                  el=child;
                }
                var up=0,down=0,inner=0;
                var root=document.scrollingElement||document.documentElement;
                while(el&&el!==document.documentElement){
                  // Frames and potentially closed custom-element shadows are opaque.
                  if(el.tagName==='IFRAME'||el.tagName==='FRAME'||
                     el.localName==='iframe'||el.localName==='frame'||
                     (el.localName&&el.localName.indexOf('-')>=0&&!el.shadowRoot)) return null;
                  var st=window.getComputedStyle(el);
                  var oy=st?st.overflowY:'';
                  var isScrollableStyle=(oy==='auto'||oy==='scroll'||oy==='overlay');
                  var isScrollableBody=(el===document.body&&el!==root&&oy!=='hidden'&&oy!=='clip');
                  // Even an empty overflow-auto list may grow after ACTION_DOWN.
                  if(isScrollableStyle&&el!==root) inner=4;
                  if((isScrollableStyle||isScrollableBody)&&el.scrollHeight>el.clientHeight+2){
                    if(el!==root) inner=4;
                    if(el.scrollTop>1) up=1;
                    if(el.scrollTop+el.clientHeight<el.scrollHeight-2) down=2;
                  }
                  if(el.assignedSlot){
                    el=el.assignedSlot;
                  }else if(el.parentElement){
                    el=el.parentElement;
                  }else{
                    var rn=el.getRootNode?el.getRootNode():null;
                    el=(rn&&rn.host)?rn.host:null;
                  }
                }
                if(root&&root.scrollHeight>root.clientHeight+2){
                  if(root.scrollTop>1) up=1;
                  if(root.scrollTop+root.clientHeight<root.scrollHeight-2) down=2;
                }
                return up|down|inner;
              }catch(e){return null;}
            })();
        """.trimIndent()
    }

    fun parseMask(rawResult: String?): Int? =
        rawResult?.trim()?.trim('"')?.toIntOrNull()?.takeIf { it in 0..7 }

    fun isKnownRoot(mask: Int?): Boolean =
        mask != null && (mask and FLAG_HAS_INNER_SCROLLER) == 0

    // A prior root scroll is not proof that the root is now at its boundary.
    fun allowsOverscroll(mask: Int?, direction: Int): Boolean =
        mask != null && isKnownRoot(mask) && (mask and direction) == 0
}
