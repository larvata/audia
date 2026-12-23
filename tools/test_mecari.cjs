// Run with Node 22+ from any working directory. No downloads or Android runtime.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const {createHash} = require('node:crypto');
const assets = path.resolve(__dirname, '../src/main/assets/mecari');
const file = name => fs.readFileSync(path.join(assets, name));

for (const line of file('SHA256SUMS.txt').toString().trim().split('\n')) {
    const [hash, name] = line.split(/\s+/);
    assert.equal(createHash('sha256').update(file(name)).digest('hex'), hash, name);
}

const context = vm.createContext({
    window: {}, console,
    loadMecariWasm: require(path.join(assets, 'mecari_wasm_wrapper.js')),
    fetch: async name => new Response(file(name))
});
const ready = vm.runInContext(file('readings.js').toString() + '\ninitialization;', context);

ready.then(() => {
    assert.equal(context.window.ready, 1);
    const read = text => {
        const {readings, pitch} = context.analyze(text);
        assert.ok(pitch.some(token => token.parts.some(part => typeof part.accentType === 'number')));
        return Array.from(readings, ([start,end,kana]) => text.slice(start,end) + '(' + kana + ')');
    };
    const sample = '今日は一日中雨だった。四月一日に東京へ行った。';
    assert.deepEqual(read(sample), ['今日(きょう)','一(いち)','日(にち)','中(じゅう)','雨(あめ)',
        '四(し)','月(がつ)','一日(ついたち)','東(とう)','京(きょう)','行(い)']);
    assert.deepEqual(read('😀　明日  日本語を話す。'), ['明日(あした)','日(に)','本(ほん)','語(ご)','話(はな)']);
    assert.deepEqual(read("今日は取り出す。"), ["今日(きょう)", "取(と)", "出(だ)"]);
    assert.ok(read("テスト中のAI").includes("中(ちゅう)"));
    assert.ok(read("部屋の中に").includes("中(なか)"));
    assert.deepEqual(read('荷物を取り出す。'), ['荷(に)','物(もつ)','取(と)','出(だ)']);
    assert.ok(read('３月１日は日曜日で祝日晴れの日でした').includes('１日(ついたち)'));
    assert.ok(context.analyze(sample).pitch.some(t => t.parts.some(p => p.hasAccent)));
    console.log('Passed runtime and model checksums, readings, UTF-16 alignment, normalization and accent checks.');
}).catch(error => {console.error(error); process.exitCode = 1;});
