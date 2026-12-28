package ai.muse.archproto

import java.util.Locale

/** Only identify the touch owner. WebView supplies the actual document edges. */
internal object PageScrollProbe {
    enum class Owner { ROOT, CONTAINED, WRAPPER }

    fun parse(raw: String?): Owner? = when (raw) {
        "\"root\"" -> Owner.ROOT
        "\"contained\"" -> Owner.CONTAINED
        "\"wrapper\"" -> Owner.WRAPPER
        else -> null
    }

    fun buildProbeJs(normX: Float, normY: Float): String {
        val nx = String.format(Locale.US, "%.4f", normX.coerceIn(0f, 1f))
        val ny = String.format(Locale.US, "%.4f", normY.coerceIn(0f, 1f))
        return """
            (function(){
              try {
                var vv=window.visualViewport;
                if(vv&&(Math.abs(vv.width-innerWidth)>2||Math.abs(vv.height-innerHeight)>2||
                    Math.abs(vv.offsetLeft)>1||Math.abs(vv.offsetTop)>1)) return null;
                var x=Math.min(innerWidth-1,$nx*innerWidth),y=Math.min(innerHeight-1,$ny*innerHeight);
                var el=document.elementFromPoint(x,y),root=document.scrollingElement;
                if(!el||!root) return null;
                while(el.shadowRoot){
                  var child=el.shadowRoot.elementFromPoint(x,y);
                  if(!child||child===el) return null;
                  el=child;
                }
                if(el.localName.indexOf('-')>=0&&!el.childElementCount&&!el.shadowRoot) return null;
                var wrapper=false;
                while(el){
                  if(el.matches('iframe,frame,object,embed,canvas,video,select,textarea')) return null;
                  var st=getComputedStyle(el);
                  if(!['auto','manipulation','pan-y','pan-x pan-y','pan-y pinch-zoom'].includes(st.touchAction))
                    return null;
                  if(el===root){
                    if(st.overscrollBehaviorY==='none'||['hidden','clip'].includes(st.overflowY)) return null;
                    if(st.overscrollBehaviorY==='contain') return 'contained';
                    return wrapper?'wrapper':'root';
                  }
                  if(['auto','scroll','overlay'].includes(st.overflowY)){
                    if(el.scrollHeight>el.clientHeight+1||st.overscrollBehaviorY!=='auto') return null;
                    wrapper=true;
                  }
                  el=el.assignedSlot||el.parentElement||el.getRootNode().host;
                }
              }catch(e){}
              return null;
            })()
        """.trimIndent()
    }
}
