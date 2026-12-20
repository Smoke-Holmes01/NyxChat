"use strict";
(() => {
  let svg;
  const output = () => document.querySelector("main");
  const sanitize = (html, styles) => DOMPurify.sanitize(html, {
    USE_PROFILES: {html:true},
    FORBID_TAGS: ["base","form","input","script","iframe","object","embed","audio","video","link","meta","button","textarea",...(styles?[]:["style"])],
    FORBID_ATTR: ["srcset","target","action","href","ping","download",...(styles?[]:["style"])],
    ALLOW_DATA_ATTR: false
  });
  function markdown(source) {
    const math = [];
    const parser = new marked.Marked({breaks:true, extensions:[{
      name:"tex", level:"inline",
      start(src) { return src.search(/\$|\\[[(]/); },
      tokenizer(src) {
        const hit = /^(?:\$\$([\s\S]+?)\$\$|\\\[([\s\S]+?)\\\]|\\\((.+?)\\\)|\$(?!\s)([^\n$]+?)\$)/.exec(src);
        if (!hit) return;
        const index = math.push([hit[1] || hit[2] || hit[3] || hit[4], !!(hit[1] || hit[2])]) - 1;
        return {type:"tex",raw:hit[0],index};
      },
      renderer(tok) { return '<span class="nyx-formula-'+tok.index+'"></span>'; }
    }]});
    const main = output();
    main.innerHTML = sanitize(parser.parse(source), false);
    for (const [index,[tex,displayMode]] of math.entries()) {
      const node = main.querySelector(".nyx-formula-"+index);
      if (node) katex.render(tex, node, {displayMode, trust:false, throwOnError:false, maxSize:20, maxExpand:500});
    }
  }
  let lib;
  async function diagram(source, node) {
    if (source.length > 30000 || /%%\s*\{|^---/m.test(source.trim())) throw Error("configuration");
    if (!lib) {
      await new Promise((resolve,reject) => {
        const script = document.createElement("script");
        script.onload = resolve;
        script.onerror = reject;
        script.src = "mermaid/dist/mermaid.min.js";
        document.head.appendChild(script);
      });
      lib = window.mermaid;
      lib.initialize({startOnLoad:false,securityLevel:"strict",theme:"default",htmlLabels:false,
        maxEdges:400,maxTextSize:30000,flowchart:{htmlLabels:false}});
    }
    const result = await lib.render("nyxGraph"+Math.floor(Math.random()*1e8), source.trim());
    node.className = "diagram";
    node.innerHTML = result.svg;
    return node.querySelector("svg");
  }
  window.nyxExport = async function() {
    try {
      const view = svg.viewBox.baseVal;
      const width = Math.ceil(view.width || svg.getBoundingClientRect().width);
      const height = Math.ceil(view.height || svg.getBoundingClientRect().height);
      const scale = Math.min(2, 3200/width, 3200/height, Math.sqrt(5000000/(width*height)));
      const copy = svg.cloneNode(true);
      copy.setAttribute("width", width); copy.setAttribute("height", height);
      copy.style.maxWidth = "none";
      const image = new Image();
      image.src = "data:image/svg+xml;charset=utf-8,"+encodeURIComponent(new XMLSerializer().serializeToString(copy));
      await image.decode();
      const canvas = document.createElement("canvas");
      canvas.width = Math.max(1, Math.round(width*scale)); canvas.height = Math.max(1, Math.round(height*scale));
      const ctx = canvas.getContext("2d");
      ctx.fillStyle = "white"; ctx.fillRect(0,0,canvas.width,canvas.height);
      ctx.drawImage(image,0,0,canvas.width,canvas.height);
      window.nyxPng = canvas.toDataURL("image/png").split(",")[1];
      document.title = "nyx-exported";
    } catch (_) { document.title = "nyx-export-failed"; }
  };
  window.nyxRead = async function(mode,encoded,dark,inline) {
    try {
      const text = new TextDecoder().decode(Uint8Array.from(atob(encoded), c=>c.charCodeAt(0)));
      document.body.className = (dark?"dark ":"") + (inline?"inline":"");
      const main = output();
      if (mode === "GRAPH") svg = await diagram(text, main);
      else if (mode === "HTML") main.innerHTML = sanitize(text,true);
      else {
        markdown(text);
        for (const code of main.querySelectorAll("pre>code.language-mermaid")) {
          try { await diagram(code.textContent,code.parentElement); } catch (_) { /* keep source */ }
        }
      }
      await document.fonts.ready;
      requestAnimationFrame(() => {
        document.title = "nyx-ready-" + Math.ceil(main.getBoundingClientRect().height);
      });
    } catch (_) {
      output().textContent = "无法渲染，请查看原文并检查格式。";
      document.title = "nyx-error";
    }
  };
})();
