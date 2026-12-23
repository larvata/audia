"use strict";
const model = "mecari_readings_pitch";
let wasm, engine;
window.ready = 0;

// Every Embind handle returned by the engine owns a native allocation.
function use(handle, body) {
    try { return body(handle); }
    finally { if (handle) handle.delete(); }
}

function check(status) {
    use(status, s => { if (!s.ok) throw new Error("Mecari initialization failed"); });
}

function transfer(bytes, load) {
    const ptr = wasm.AllocBuffer(bytes.length);
    if (!ptr) throw new Error("Mecari allocation failed");
    try {
        wasm.HEAPU8.set(bytes, ptr);
        check(load(ptr, bytes.length));
    } finally { wasm.FreeBuffer(ptr); }
}

async function asset(name) {
    const response = await fetch(name);
    if (!response.ok) throw new Error("Missing Mecari asset");
    return response;
}

async function start() {
    wasm = await loadMecariWasm();
    engine = new wasm.MecariWebDemoEngine();
    const aligner = await asset("mecari_pron_aligner.bin");
    transfer(new Uint8Array(await aligner.arrayBuffer()), (p,n) => engine.loadPronAlignerBytesPtr(p,n));
    const reader = (await asset(model + ".bin.xz")).body.getReader();
    const decoder = new wasm.StreamingXzDecompressor();
    try {
        for (;;) {
            const chunk = await reader.read();
            if (chunk.done) break;
            transfer(chunk.value, (p,n) => decoder.feedChunkPtr(p,n));
        }
        check(engine.loadModelFromDecompressor(model, decoder));
    } finally { decoder.delete(); }
    window.ready = 1;
}

const initialization = start().catch(() => { window.ready = -1; });

const kanji = /[\p{Script=Han}々]/u;
// Keep indivisible readings together even if the aligner suggests a split.
const grouped = new Set(["今日:きょう", "明日:あした", "明日:あす", "昨日:きのう",
    "大人:おとな", "一日:ついたち", "二十日:はつか", "今年:ことし", "一人:ひとり",
    "二人:ふたり", "今朝:けさ", "明後日:あさって", "一昨日:おととい"]);

function align(input, token, edits, reading, offset, result) {
    const surface = token.surface;
    if (!reading || !kanji.test(surface)) return;
    if (grouped.has(surface + ":" + reading)) {
        result.push([offset, offset + surface.length, reading]);
        return;
    }
    const options = {
        mode: wasm.PronCompareMode.STRICT, fineGrained: true, mergeTrivialSpans: false,
        vowelEqChoonpu: false, haEqWa: false, heEqE: false, woEqO: false,
        isSemiotic: token.isSemiotic
    };
    const aligned = edits ? engine.alignTokenPronunciation(input, edits, token.origByteBegin,
        token.origByteEnd, token.normalizedSurface, token.normByteBegin, reading, options)
        : engine.alignPronunciation(surface, reading, options);
    use(aligned, status => {
        if (!status.ok) throw new Error("Alignment failed");
        use(status.value, spans => {
            let pos = 0;
            for (let i = 0; i < spans.size(); i++) {
                const span = spans.get(i);
                if (!surface.startsWith(span.text, pos)) throw new Error("Alignment mismatch");
                const end = pos + span.text.length;
                if (!span.isTrivial && span.pronunciation && kanji.test(span.text))
                    result.push([offset + pos, offset + end, span.pronunciation]);
                pos = end;
            }
            if (pos !== surface.length) throw new Error("Incomplete alignment");
        });
    });
}

function analyze(input) {
    return use(engine.analyze(model, input), status => {
        if (!status.ok) throw new Error("Analysis failed");
        return use(status.value, analysis => {
            if (!analysis.hasPitchAccent) throw new Error("Missing pitch model");
            const readings = [], pitch = [];
            let offset = 0;
            // JS and Android both index UTF-16. Use original token text for ruby;
            // Mecari byte offsets are only for its ICU normalization mapping.
            use(analysis.hasNormalizationChanges ? analysis.normalizationEdits : null, edits =>
                use(analysis.tokens, tokens => {
                    for (let i = 0; i < tokens.size(); i++) use(tokens.get(i), token => {
                        offset += token.leadingWhitespace.length;
                        if (!input.startsWith(token.surface, offset)) throw new Error("Token mismatch");
                        const parts = use(token.pronParts, vec =>
                            Array.from({length: vec.size()}, (_, j) => vec.get(j)));
                        pitch.push({start: offset, end: offset + token.surface.length, parts});
                        align(input, token, edits, parts.map(p => p.pronunciation).join(""), offset, readings);
                        offset += token.surface.length;
                    });
                }));
            return {readings, pitch};
        });
    });
}
