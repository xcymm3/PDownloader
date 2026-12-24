// One snapshot per request. Keep node references inside this document only.
(function (key) {
    if (!document.body) return null;
    const skip = 'script,style,noscript,template,textarea,input,select,pre,code,kbd,samp,svg,canvas,video,audio,[hidden],[aria-hidden="true"],[translate="no"],.notranslate';
    const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
    const entries = [];
    let length = 0, sample = '', truncated = false;
    for (let node = walker.nextNode(); node; node = walker.nextNode()) {
        const parent = node.parentElement;
        const original = node.data;
        const text = original.trim();
        if (!text || !parent || parent.isContentEditable || parent.closest(skip)) continue;
        if (!/[a-z\u3040-\u30ff\u3400-\u9fff\uac00-\ud7af]/i.test(text) || /^(https?:\/\/|www\.)\S+$/i.test(text)) continue;
        if (!parent.getClientRects().length || getComputedStyle(parent).visibility !== 'visible') continue;
        if (entries.length >= 5000 || length + text.length > 250000) {
            truncated = true;
            break;
        }
        entries.push({node, original, text});
        length += text.length;
        if (sample.length < 1200) sample += text.slice(0, 1200) + ' ';
    }
    const parts = [];
    const valid = entry => entry.node.isConnected && entry.node.data === entry.original &&
        entry.node.parentElement && !entry.node.parentElement.isContentEditable && !entry.node.parentElement.closest(skip);
    window[key] = {
        prepare(language) {
            const letters = {en: /[a-z]/i, ja: /[\u3040-\u30ff\u3400-\u9fff]/, ko: /[\uac00-\ud7af]/}[language];
            for (const entry of entries) {
                if (!letters.test(entry.text)) continue;
                let rest = entry.text;
                entry.output = '';
                while (rest.length > 800) {
                    const head = rest.slice(0, 800);
                    let cut = Math.max(...['。','！','？','\n','. ',' '].map(c => head.lastIndexOf(c))) + 1;
                    if (cut < 200) cut = /[\uD800-\uDBFF]/.test(head[799]) ? 799 : 800;
                    parts.push({entry, value: rest.slice(0, cut), last: false});
                    rest = rest.slice(cut);
                }
                parts.push({entry, value: rest, last: true});
            }
            return parts.length;
        },
        read(start, count) {
            return parts.slice(start, start + count).map(part => part.value);
        },
        write(start, values) {
            values.forEach((value, index) => {
                const {entry, last} = parts[start + index];
                entry.output += value;
                if (last && valid(entry)) {
                    entry.translated = entry.original.replace(entry.text, () => entry.output);
                    entry.node.data = entry.translated;
                }
            });
            return true;
        },
        restore() {
            for (const entry of entries) {
                if (entry.node.isConnected && entry.node.data === entry.translated) entry.node.data = entry.original;
            }
            delete window[key];
        }
    };
    return {sample: sample.slice(0, 1200), lang: document.documentElement.lang, truncated};
})
