package ai.muse.archproto

import java.util.Locale

/**
 * Lightweight DOM scrollability probe for touch-down coordinates.
 * Prevents WebView's root-only `canScrollVertically()` check from hijacking
 * touches inside nested scrollable containers (e.g. YouTube mobile watch page
 * bottom panels / comments / description drawers and SPAs with inner scrollers).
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
                var x=Math.round($nx*(window.innerWidth||1));
                var y=Math.round($ny*(window.innerHeight||1));
                var el=document.elementFromPoint(x,y);
                if(!el) return null;
                var up=0,down=0,inner=0;
                var root=document.scrollingElement||document.documentElement;
                while(el&&el!==document.documentElement){
                  var st=window.getComputedStyle(el);
                  var oy=st?st.overflowY:'';
                  var isScrollableStyle=(oy==='auto'||oy==='scroll'||oy==='overlay');
                  var isScrollableBody=(el===document.body&&el!==root&&oy!=='hidden'&&oy!=='clip');
                  if((isScrollableStyle||isScrollableBody)&&el.scrollHeight>el.clientHeight+2){
                    if(el!==root) inner=4;
                    if(el.scrollTop>1) up=1;
                    if(el.scrollTop+el.clientHeight<el.scrollHeight-2) down=2;
                  }
                  if(el.parentElement){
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

    // 判定前にACTION_CANCELを送ると、応答が遅いページで一覧のスクロールを中断してしまう。
    fun allowsOverscroll(mask: Int?, direction: Int, rootMoved: Boolean): Boolean =
        mask != null && (mask and FLAG_HAS_INNER_SCROLLER) == 0 &&
            (rootMoved || (mask and direction) == 0)
}
