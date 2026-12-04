package com.duko.app.mistake;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import com.duko.app.UiKit;
import java.io.ByteArrayOutputStream;
import java.io.File;

/**
 * 离线可用的 Markdown + LaTeX + 题目配图渲染视图（基于原生 WebView，零外部依赖）：
 * - 支持行内公式 $...$ / \(...\) 与块级公式 $$...$$ / \[...\]
 * - 内置纯离线 JS LaTeX 排版引擎（分式、根号、上下标、希腊字母、积分求和、矩阵、分段函数等），无网也能清晰渲染
 * - 支持可选的裁剪后题干配图 questionImagePath（以安全压缩 Base64 内嵌，规避 WebView file:// 权限限制）
 */
public class KatexRendererView extends FrameLayout {
    private final WebView webView;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private String backgroundHex = UiKit.hex(UiKit.SURFACE);
    private String lastMarkdown = "";
    private String lastImagePath = null;

    public KatexRendererView(Context context) {
        super(context);
        webView = new WebView(context);
        webView.setBackgroundColor(Color.TRANSPARENT);
        webView.setVerticalScrollBarEnabled(false);
        webView.setHorizontalScrollBarEnabled(false);

        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(false);
        ws.setAllowFileAccess(false);
        ws.setAllowContentAccess(false);
        ws.setBuiltInZoomControls(false);
        ws.setDisplayZoomControls(false);
        ws.setLoadWithOverviewMode(false);
        ws.setUseWideViewPort(false);
        ws.setBlockNetworkLoads(true);

        webView.addJavascriptInterface(new HeightBridge(), "DukoMathBridge");
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                view.evaluateJavascript(
                    "(function(){var r=document.getElementById('root');if(r&&window.DukoMathBridge){window.DukoMathBridge.onHeight(Math.ceil(r.scrollHeight));}})();",
                    null
                );
            }
        });

        int initHeight = dp(72);
        addView(webView, new LayoutParams(LayoutParams.MATCH_PARENT, initHeight));
    }

    private final class HeightBridge {
        @JavascriptInterface
        public void onHeight(final int cssPx) {
            mainHandler.post(() -> {
                if (cssPx <= 0) return;
                float density = getResources().getDisplayMetrics().density;
                int targetPx = Math.max(dp(44), Math.round((cssPx + 14) * density));
                ViewGroup.LayoutParams lp = webView.getLayoutParams();
                if (lp != null && Math.abs(lp.height - targetPx) > 4) {
                    lp.height = targetPx;
                    webView.setLayoutParams(lp);
                    requestLayout();
                }
            });
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onVisibilityChanged(android.view.View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility == VISIBLE) {
            mainHandler.postDelayed(() -> {
                try {
                    webView.evaluateJavascript(
                        "(function(){if(typeof reportH==='function')reportH();})();",
                        null
                    );
                } catch (Exception ignored) {}
            }, 60);
        }
    }

    public void setCardBackgroundColor(int color) {
        this.backgroundHex = (color == Color.TRANSPARENT)
            ? "transparent"
            : String.format("#%06X", (0xFFFFFF & color));
        setBackgroundColor(color);
        if (!lastMarkdown.isEmpty() || lastImagePath != null) {
            renderInternal(lastMarkdown, lastImagePath);
        }
    }

    public void setContent(String markdown) {
        setContent(markdown, null);
    }

    public void setContent(String markdown, String questionImagePath) {
        this.lastMarkdown = markdown != null ? markdown : "";
        this.lastImagePath = questionImagePath;
        renderInternal(this.lastMarkdown, this.lastImagePath);
    }

    public void destroyView() {
        try {
            webView.loadUrl("about:blank");
            webView.destroy();
        } catch (Exception ignored) {}
    }

    private void renderInternal(String markdown, String imagePath) {
        StringBuilder imgTags = new StringBuilder();
        if (imagePath != null && !imagePath.trim().isEmpty()) {
            for (String seg : imagePath.split("\\|")) {
                String dataUrl = encodeImageDataUrl(seg.trim());
                if (!dataUrl.isEmpty()) {
                    imgTags.append("<div class='q-img-wrap'><img class='q-img' src='")
                        .append(dataUrl).append("' alt='题目图示'/></div>");
                }
            }
        }
        int minH = imgTags.length() > 0 ? dp(220) : dp(52);
        ViewGroup.LayoutParams lp = webView.getLayoutParams();
        if (lp != null && lp.height < minH) {
            lp.height = minH;
            webView.setLayoutParams(lp);
        }
        String html = buildHtml(markdown, imgTags.toString(), backgroundHex);
        webView.loadDataWithBaseURL("https://duko.local/", html, "text/html", "UTF-8", null);
    }

    private String encodeImageDataUrl(String path) {
        if (path == null || path.trim().isEmpty()) return "";
        try {
            File f = new File(path);
            if (!f.exists() || !f.isFile()) return "";
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, opts);
            int maxDim = 1080;
            int sample = 1;
            int w = opts.outWidth;
            int h = opts.outHeight;
            while (w / sample > maxDim || h / sample > maxDim) {
                sample *= 2;
            }
            BitmapFactory.Options decodeOpts = new BitmapFactory.Options();
            decodeOpts.inSampleSize = sample;
            Bitmap bmp = BitmapFactory.decodeFile(path, decodeOpts);
            if (bmp == null) return "";
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.JPEG, 82, baos);
            bmp.recycle();
            return "data:image/jpeg;base64," + Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP);
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * 修复 LLM 在 JSON 中未双写反斜杠导致的控制字符污染（如 \frac -> \f+rac、\to -> \t+o、\beta -> \b+eta）。
     */
    public static String sanitizeCorruptedLatex(String s) {
        if (s == null || s.isEmpty()) return "";
        String r = s;
        r = r.replaceAll("\f(rac|orall|lat)", "\\\\f$1");
        r = r.replaceAll("\t(o\\b|imes|heta|ext|an\\b|frac|au|riangle|herefore|op)", "\\\\t$1");
        r = r.replaceAll("\b(eta|ar|egin|m\\b|inom|ig|ullet|ecause|oldsymbol)", "\\\\b$1");
        r = r.replaceAll("\r(ight|ho\\b|m\\b)", "\\\\r$1");
        return r;
    }

    private static String escapeJsString(String s) {
        if (s == null) return "";
        s = sanitizeCorruptedLatex(s);
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\': sb.append("\\\\"); break;
                case '"': sb.append("\\\""); break;
                case '\n': sb.append("\\n"); break;
                case '\r': break;
                case '\t': sb.append("\\t"); break;
                case '\f': sb.append("\\f"); break;
                case '\b': sb.append("\\b"); break;
                case '\u2028': sb.append("\\u2028"); break;
                case '\u2029': sb.append("\\u2029"); break;
                case '<': sb.append("\\u003C"); break;
                case '>': sb.append("\\u003E"); break;
                default: sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String buildHtml(String markdown, String imgTagHtml, String bgHex) {
        String escapedMd = escapeJsString(markdown);
        String imgTag = imgTagHtml != null ? imgTagHtml : "";
        boolean dark = UiKit.isDark();
        String fg = UiKit.hex(UiKit.TEXT);
        String fgSub = UiKit.hex(UiKit.TEXT_SUB);
        String surfSoft = UiKit.hex(UiKit.SURFACE_SOFT);
        String acc = UiKit.hex(UiKit.ACCENT);
        String accSoft = UiKit.hex(UiKit.ACCENT_SOFT);
        String bdr = dark ? "rgba(243,237,231,0.16)" : "rgba(58,38,34,0.14)";

        return "<!DOCTYPE html><html><head><meta charset='utf-8'>"
            + "<meta name='viewport' content='width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no'>"
            + "<style>"
            + "html,body{margin:0;padding:0;background:" + bgHex + ";color:" + fg + ";"
            + "font-family:-apple-system,BlinkMacSystemFont,'Noto Sans SC',sans-serif;font-size:15px;line-height:1.68;word-wrap:break-word;}"
            + "#root{padding:2px 2px 4px 2px;}"
            + ".q-img-wrap{margin:0 0 10px 0;text-align:center;}"
            + ".q-img{max-width:100%;max-height:240px;border-radius:10px;border:1px solid " + bdr + ";object-fit:contain;background:" + surfSoft + ";}"
            + "h1,h2,h3{margin:10px 0 6px 0;color:" + fg + ";font-weight:700;}"
            + "h1{font-size:18px;}h2{font-size:16.5px;}h3{font-size:15.5px;}"
            + "p{margin:0 0 8px 0;}"
            + "p:last-child{margin-bottom:0;}"
            + "ul,ol{margin:4px 0 8px 0;padding-left:20px;}"
            + "li{margin:2px 0;}"
            + "blockquote{margin:6px 0;padding:6px 10px;border-left:3px solid " + acc + ";background:" + surfSoft + ";color:" + fgSub + ";border-radius:0 8px 8px 0;}"
            + "code{font-family:ui-monospace,monospace;font-size:13px;background:" + accSoft + ";color:" + acc + ";padding:1px 5px;border-radius:5px;}"
            + "pre{margin:8px 0;padding:10px 12px;background:#151517;color:#E8E6E1;border-radius:10px;overflow-x:auto;font-size:12.5px;line-height:1.5;}"
            + "pre code{background:transparent;color:#E8E6E1;padding:0;}"
            + "table{border-collapse:collapse;width:100%;margin:8px 0;font-size:13px;}"
            + "th,td{border:1px solid " + bdr + ";padding:6px 8px;text-align:left;}"
            + "th{background:" + accSoft + ";color:" + acc + ";font-weight:700;}"
            /* Offline Math CSS */
            + ".m-block{display:block;text-align:center;margin:10px 0;padding:8px 6px;background:" + surfSoft + ";border-radius:10px;overflow-x:auto;}"
            + ".m-inline{display:inline-block;vertical-align:baseline;padding:0 1px;}"
            + ".m-math{font-family:'Times New Roman',Georgia,'Noto Serif',serif;font-size:1.06em;color:" + fg + ";}"
            + ".m-var{font-style:italic;}"
            + ".m-rm{font-style:normal;}"
            + ".m-bf{font-weight:700;font-style:normal;}"
            + ".m-op{padding:0 2px;font-style:normal;}"
            + ".m-frac{display:inline-flex;flex-direction:column;align-items:center;vertical-align:middle;margin:0 2px;line-height:1.15;font-size:0.92em;}"
            + ".m-num{padding:0 3px 1px 3px;border-bottom:1.2px solid " + fg + ";text-align:center;}"
            + ".m-den{padding:1px 3px 0 3px;text-align:center;}"
            + ".m-sqrt{display:inline-flex;align-items:stretch;vertical-align:middle;margin:0 2px;}"
            + ".m-rad{font-size:1.15em;line-height:1;margin-right:-1px;}"
            + ".m-rad-body{border-top:1.2px solid " + fg + ";padding:1px 3px 0 3px;line-height:1.2;}"
            + ".m-root-idx{font-size:0.65em;vertical-align:super;margin-right:-3px;}"
            + ".m-sup{font-size:0.74em;vertical-align:super;line-height:0;}"
            + ".m-sub{font-size:0.74em;vertical-align:sub;line-height:0;}"
            + ".m-over{display:inline-block;border-top:1.2px solid " + fg + ";padding-top:1px;line-height:1.1;}"
            + ".m-vec{position:relative;display:inline-block;}"
            + ".m-vec::before{content:'\\2192';position:absolute;top:-0.62em;left:0;right:0;text-align:center;font-size:0.68em;font-style:normal;}"
            + ".m-hat{position:relative;display:inline-block;}"
            + ".m-hat::before{content:'^';position:absolute;top:-0.55em;left:0;right:0;text-align:center;font-size:0.75em;font-style:normal;}"
            + ".m-cases{display:inline-flex;align-items:center;vertical-align:middle;}"
            + ".m-brace{font-size:2.1em;font-weight:300;line-height:1;margin-right:3px;}"
            + ".m-mat{display:inline-table;vertical-align:middle;border-collapse:collapse;}"
            + ".m-mat td{border:none;padding:1px 6px;text-align:center;}"
            + ".m-bigop{font-size:1.25em;vertical-align:middle;font-style:normal;}"
            + ".m-lim{display:inline-flex;flex-direction:column;align-items:center;vertical-align:middle;line-height:1.05;margin:0 3px;}"
            + ".m-lim-op{font-style:normal;}"
            + ".m-lim-sub{font-size:0.68em;margin-top:1px;}"
            + "</style></head><body><div id='root'>" + imgTag + "<div id='md'></div></div>"
            + "<script>"
            + "const RAW = \"" + escapedMd + "\";"
            + "function escHtml(s){return s.replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;');}"
            + "const SYM={"
            + "alpha:'α',beta:'β',gamma:'γ',delta:'δ',epsilon:'ε',varepsilon:'ε',zeta:'ζ',eta:'η',theta:'θ',vartheta:'ϑ',"
            + "iota:'ι',kappa:'κ',lambda:'λ',mu:'μ',nu:'ν',xi:'ξ',pi:'π',rho:'ρ',sigma:'σ',tau:'τ',upsilon:'υ',phi:'φ',varphi:'φ',"
            + "chi:'χ',psi:'ψ',omega:'ω',Gamma:'Γ',Delta:'Δ',Theta:'Θ',Lambda:'Λ',Xi:'Ξ',Pi:'Π',Sigma:'Σ',Phi:'Φ',Psi:'Ψ',Omega:'Ω',"
            + "pm:'±',mp:'∓',times:'×',div:'÷',cdot:'·',ast:'∗',star:'⋆',circ:'∘',bullet:'•',"
            + "le:'≤',leq:'≤',ge:'≥',geq:'≥',ne:'≠',neq:'≠',approx:'≈',equiv:'≡',sim:'∼',simeq:'≃',cong:'≅',propto:'∝',"
            + "infty:'∞',partial:'∂',nabla:'∇',forall:'∀',exists:'∃',emptyset:'∅',varnothing:'∅',"
            + "in:'∈',notin:'∉',subset:'⊂',subseteq:'⊆',supset:'⊃',supseteq:'⊇',cup:'∪',cap:'∩',setminus:'∖',"
            + "to:'→',rightarrow:'→',leftarrow:'←',leftrightarrow:'↔',Rightarrow:'⇒',Leftarrow:'⇐',Leftrightarrow:'⇔',implies:'⇒',iff:'⇔',mapsto:'↦',"
            + "angle:'∠',triangle:'△',perp:'⊥',parallel:'∥',therefore:'∴',because:'∵',degree:'°',prime:'′',"
            + "sum:'∑',prod:'∏',int:'∫',iint:'∬',oint:'∮',lim:'lim',sin:'sin',cos:'cos',tan:'tan',cot:'cot',sec:'sec',csc:'csc',"
            + "arcsin:'arcsin',arccos:'arccos',arctan:'arctan',log:'log',ln:'ln',lg:'lg',exp:'exp',max:'max',min:'min',sup:'sup',inf:'inf',det:'det',gcd:'gcd',"
            + "ldots:'…',cdots:'⋯',vdots:'⋮',ddots:'⋱',quad:' ',qquad:'  ',',':' ',';':' ',' ':' '"
            + "};"
            + "function readGroup(str,idx){"
            + "  while(idx<str.length && str[idx]===' ') idx++;"
            + "  if(idx>=str.length) return ['',idx];"
            + "  if(str[idx]==='{'){"
            + "    let d=0,s=idx+1,i=idx;"
            + "    for(;i<str.length;i++){if(str[i]==='{')d++;else if(str[i]==='}'){d--;if(d===0) return [str.slice(s,i),i+1];}}"
            + "    return [str.slice(s),str.length];"
            + "  }"
            + "  if(str[idx]==='\\\\'){"
            + "    let j=idx+1; while(j<str.length && /[a-zA-Z]/.test(str[j])) j++;"
            + "    if(j===idx+1 && j<str.length) j++;"
            + "    return [str.slice(idx,j),j];"
            + "  }"
            + "  return [str[idx],idx+1];"
            + "}"
            + "function renderLatex(tex){"
            + "  if(!tex) return '';"
            + "  tex=tex.replace(/\\\\begin\\{(cases|pmatrix|bmatrix|matrix|aligned)\\}([\\s\\S]*?)\\\\end\\{\\1\\}/g,function(_,env,body){"
            + "    let rows=body.trim().split(/\\\\\\\\/).map(r=>r.trim()).filter(Boolean);"
            + "    let inner='<table class=\"m-mat\">'+rows.map(r=>'<tr>'+r.split('&').map(c=>'<td>'+renderLatex(c.trim())+'</td>').join('')+'</tr>').join('')+'</table>';"
            + "    if(env==='cases') return '<span class=\"m-cases\"><span class=\"m-brace\">{</span>'+inner+'</span>';"
            + "    if(env==='pmatrix') return '<span class=\"m-cases\"><span class=\"m-brace\">(</span>'+inner+'<span class=\"m-brace\">)</span></span>';"
            + "    if(env==='bmatrix') return '<span class=\"m-cases\"><span class=\"m-brace\">[</span>'+inner+'<span class=\"m-brace\">]</span></span>';"
            + "    return inner;"
            + "  });"
            + "  let out='',i=0;"
            + "  while(i<tex.length){"
            + "    let ch=tex[i];"
            + "    if(ch==='\\\\'){"
            + "      if(i+1<tex.length && tex[i+1]==='\\\\'){out+='<br/>';i+=2;continue;}"
            + "      let j=i+1; while(j<tex.length && /[a-zA-Z]/.test(tex[j])) j++;"
            + "      let cmd=tex.slice(i+1,j);"
            + "      if(!cmd && j<tex.length){cmd=tex[j];j++;}"
            + "      i=j;"
            + "      if(cmd==='frac'||cmd==='dfrac'||cmd==='tfrac'){"
            + "        let [num,i1]=readGroup(tex,i); let [den,i2]=readGroup(tex,i1); i=i2;"
            + "        out+='<span class=\"m-frac\"><span class=\"m-num\">'+renderLatex(num)+'</span><span class=\"m-den\">'+renderLatex(den)+'</span></span>';"
            + "      }else if(cmd==='sqrt'){"
            + "        let idxHtml=''; while(i<tex.length && tex[i]===' ') i++;"
            + "        if(tex[i]==='['){let e=tex.indexOf(']',i);if(e>i){idxHtml='<span class=\"m-root-idx\">'+renderLatex(tex.slice(i+1,e))+'</span>';i=e+1;}}"
            + "        let [body,i1]=readGroup(tex,i); i=i1;"
            + "        out+=idxHtml+'<span class=\"m-sqrt\"><span class=\"m-rad\">√</span><span class=\"m-rad-body\">'+renderLatex(body)+'</span></span>';"
            + "      }else if(cmd==='text'||cmd==='mathrm'||cmd==='operatorname'){"
            + "        let [body,i1]=readGroup(tex,i); i=i1; out+='<span class=\"m-rm\">'+escHtml(body)+'</span>';"
            + "      }else if(cmd==='mathbf'||cmd==='boldsymbol'||cmd==='bm'){"
            + "        let [body,i1]=readGroup(tex,i); i=i1; out+='<span class=\"m-bf\">'+renderLatex(body)+'</span>';"
            + "      }else if(cmd==='overline'||cmd==='bar'){"
            + "        let [body,i1]=readGroup(tex,i); i=i1; out+='<span class=\"m-over\">'+renderLatex(body)+'</span>';"
            + "      }else if(cmd==='vec'||cmd==='overrightarrow'){"
            + "        let [body,i1]=readGroup(tex,i); i=i1; out+='<span class=\"m-vec\">'+renderLatex(body)+'</span>';"
            + "      }else if(cmd==='hat'){"
            + "        let [body,i1]=readGroup(tex,i); i=i1; out+='<span class=\"m-hat\">'+renderLatex(body)+'</span>';"
            + "      }else if(cmd==='left'||cmd==='right'){"
            + "        while(i<tex.length && tex[i]===' ') i++;"
            + "        if(i<tex.length){let d=tex[i];i++;if(d==='\\\\' && i<tex.length){d=tex[i];i++;} if(d!=='.') out+='<span class=\"m-op\">'+escHtml(d)+'</span>';}"
            + "      }else if(cmd==='displaystyle'||cmd==='limits'||cmd==='nolimits'||cmd==='!'){"
            + "      }else if(cmd==='lim'){"
            + "        while(i<tex.length && tex[i]===' ') i++;"
            + "        if(i<tex.length && tex[i]==='_'){"
            + "          let [sub,i1]=readGroup(tex,i+1); i=i1;"
            + "          out+='<span class=\"m-lim\"><span class=\"m-lim-op\">lim</span><span class=\"m-lim-sub\">'+renderLatex(sub)+'</span></span>';"
            + "        }else{"
            + "          out+='<span class=\"m-rm\">lim</span>';"
            + "        }"
            + "      }else if(SYM[cmd]!==undefined){"
            + "        let cls=(cmd==='sum'||cmd==='prod'||cmd==='int'||cmd==='iint'||cmd==='oint')?'m-bigop':'m-rm';"
            + "        out+='<span class=\"'+cls+'\">'+SYM[cmd]+'</span>';"
            + "      }else if(cmd==='{'||cmd==='}'||cmd==='%'||cmd==='&'||cmd==='#'||cmd==='_'){"
            + "        out+=escHtml(cmd);"
            + "      }else{"
            + "        out+='<span class=\"m-rm\">'+escHtml(cmd)+'</span>';"
            + "      }"
            + "    }else if(ch==='^'){"
            + "      let [g,i1]=readGroup(tex,i+1); i=i1; out+='<sup class=\"m-sup\">'+renderLatex(g)+'</sup>';"
            + "    }else if(ch==='_'){"
            + "      let [g,i1]=readGroup(tex,i+1); i=i1; out+='<sub class=\"m-sub\">'+renderLatex(g)+'</sub>';"
            + "    }else if(ch==='{'||ch==='}'){"
            + "      i++;"
            + "    }else if(/[a-zA-Z]/.test(ch)){"
            + "      out+='<span class=\"m-var\">'+ch+'</span>'; i++;"
            + "    }else if(/[+=\\-<>]/.test(ch)){"
            + "      out+='<span class=\"m-op\">'+escHtml(ch)+'</span>'; i++;"
            + "    }else{"
            + "      out+=escHtml(ch); i++;"
            + "    }"
            + "  }"
            + "  return out;"
            + "}"
            + "function renderMarkdown(src){"
            + "  const mathStore=[];"
            + "  function stash(html){const id=mathStore.length;mathStore.push(html);return '@@MATH_'+id+'@@';}"
            + "  let s=src.replace(/```([\\w-]*)\\n([\\s\\S]*?)```/g,(_,l,c)=>stash('<pre><code>'+escHtml(c)+'</code></pre>'));"
            + "  s=s.replace(/\\$\\$([\\s\\S]+?)\\$\\$/g,(_,t)=>stash('<div class=\"m-block m-math\">'+renderLatex(t.trim())+'</div>'));"
            + "  s=s.replace(/\\\\\\[([\\s\\S]+?)\\\\\\]/g,(_,t)=>stash('<div class=\"m-block m-math\">'+renderLatex(t.trim())+'</div>'));"
            + "  s=s.replace(/\\\\\\((.+?)\\\\\\)/g,(_,t)=>stash('<span class=\"m-inline m-math\">'+renderLatex(t.trim())+'</span>'));"
            + "  s=s.replace(/(?<!\\\\)\\$([^\\$]{1,600}?)\\$/g,function(m,t){if(t.indexOf('\\n')>=0 && t.indexOf('\\\\')<0) return m; return stash('<span class=\"m-inline m-math\">'+renderLatex(t.trim())+'</span>');});"
            + "  let lines=s.split('\\n'), html='', inUl=false, inOl=false;"
            + "  function closeLists(){if(inUl){html+='</ul>';inUl=false;}if(inOl){html+='</ol>';inOl=false;}}"
            + "  function inlineFmt(t){"
            + "    t=escHtml(t);"
            + "    t=t.replace(/`([^`]+?)`/g,'<code>$1</code>');"
            + "    t=t.replace(/\\*\\*([^*]+?)\\*\\*/g,'<strong>$1</strong>');"
            + "    t=t.replace(/\\*([^*]+?)\\*/g,'<em>$1</em>');"
            + "    return t;"
            + "  }"
            + "  for(let i=0;i<lines.length;i++){"
            + "    let line=lines[i], tr=line.trim();"
            + "    if(!tr){closeLists();continue;}"
            + "    if(/^@@MATH_\\d+@@$/.test(tr)){closeLists();html+=tr;continue;}"
            + "    if(tr.startsWith('### ')){closeLists();html+='<h3>'+inlineFmt(tr.slice(4))+'</h3>';}"
            + "    else if(tr.startsWith('## ')){closeLists();html+='<h2>'+inlineFmt(tr.slice(3))+'</h2>';}"
            + "    else if(tr.startsWith('# ')){closeLists();html+='<h1>'+inlineFmt(tr.slice(2))+'</h1>';}"
            + "    else if(tr.startsWith('> ')){closeLists();html+='<blockquote>'+inlineFmt(tr.slice(2))+'</blockquote>';}"
            + "    else if(/^[-*]\\s+/.test(tr)){if(!inUl){closeLists();html+='<ul>';inUl=true;}html+='<li>'+inlineFmt(tr.replace(/^[-*]\\s+/,''))+'</li>';}"
            + "    else if(/^\\d+\\.\\s+/.test(tr)){if(!inOl){closeLists();html+='<ol>';inOl=true;}html+='<li>'+inlineFmt(tr.replace(/^\\d+\\.\\s+/,''))+'</li>';}"
            + "    else{closeLists();html+='<p>'+inlineFmt(line)+'</p>';}"
            + "  }"
            + "  closeLists();"
            + "  html=html.replace(/@@MATH_(\\d+)@@/g,(_,id)=>mathStore[Number(id)]||'');"
            + "  return html;"
            + "}"
            + "document.getElementById('md').innerHTML = renderMarkdown(RAW);"
            + "function reportH(){try{var r=document.getElementById('root');if(r&&window.DukoMathBridge){var h=Math.ceil(r.scrollHeight);if(h>0)window.DukoMathBridge.onHeight(h);}}catch(e){}}"
            + "if(typeof ResizeObserver!=='undefined'){try{new ResizeObserver(reportH).observe(document.getElementById('root'));}catch(e){}}"
            + "reportH(); setTimeout(reportH, 60); setTimeout(reportH, 240);"
            + "document.querySelectorAll('img').forEach(function(im){im.addEventListener('load',reportH);});"
            + "</script></body></html>";
    }
}
