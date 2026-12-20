import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync, readdirSync } from 'node:fs'
import { createHash } from 'node:crypto'

for (const [category, asset, count] of [
    ['book-cozy', 'quote-backgrounds.json', 12],
    ['nature', 'quote-backgrounds-nature.json', 12],
    ['night', 'quote-backgrounds-night.json', 10],
    ['minimal', 'quote-backgrounds-minimal.json', 10],
    ['sunsets', 'quote-backgrounds-sunsets.json', 8],
    ['romance', 'quote-backgrounds-romance.json', 8],
    ['sea', 'quote-backgrounds-sea.json', 8],
    ['melancholy', 'quote-backgrounds-melancholy.json', 8],
    ['botanical', 'quote-backgrounds-botanical.json', 6],
    ['animals', 'quote-backgrounds-animals.json', 8],
    ['city', 'quote-backgrounds-city.json', 6],
    ['fantasy', 'quote-backgrounds-fantasy.json', 6],
]) {
    const base = new URL('../../server/quote-backgrounds/' + category + '/', import.meta.url)
    const packed = new URL('../../app/src/main/assets/' + asset, import.meta.url)
    const bytes = readFileSync(new URL('manifest.json', base))
    const catalog = JSON.parse(bytes)

    test(category + ' • the app pins the published catalog without packaging the illustrations', () => {
        assert.deepEqual(JSON.parse(readFileSync(packed)), catalog)
        assert.equal(catalog.category, category)
        assert.equal(catalog.baseUrl, 'https://tapex-reader.ru/quote-backgrounds/' + category + '/')
        assert.equal(catalog.backgrounds.length, count)
        const webps = readdirSync(base).filter(name => name.endsWith('.webp'))
        assert.deepEqual(catalog.backgrounds.map(item => item.file).sort(), webps.sort())
        const assets = readdirSync(new URL('.', packed), { recursive: true })
        for (const name of webps) assert.ok(!assets.some(file => file.endsWith(name)))
    })

    test(category + ' • each catalog palette matches the documented text and accent colours', () => {
        const guide = readFileSync(new URL('../palettes.txt', base), 'utf8')
        const palettes = new Map()
        for (const [, id, text, accent] of guide.matchAll(/^([a-z-]+) +(#\w{6}) +(#\w{6}) /gm)) {
            assert.ok(!palettes.has(id), id)
            palettes.set(id, [text, accent])
        }
        for (const { id, textColor, accentColor } of catalog.backgrounds) {
            assert.match(textColor, /^#[0-9A-F]{6}$/i)
            assert.match(accentColor, /^#[0-9A-F]{6}$/i)
            assert.deepEqual(palettes.get(id), [textColor, accentColor], id)
        }
    })

    test(category + ' • each background has a distinct full-size mirror, digest and safe text bounds', () => {
        assert.deepEqual([catalog.width, catalog.height], [1080, 1350])
        const seen = new Set()
        for (const item of catalog.backgrounds) {
            assert.match(item.id, /^[a-z-]+$/)
            assert.equal(item.file, item.id + '.webp')
            const url = new URL(item.fallback)
            assert.equal(url.origin, 'https://i.postimg.cc')
            assert.equal(url.pathname.split('/').pop(), item.file)
            const picture = readFileSync(new URL(item.file, base))
            assert.equal(picture.length, item.bytes)
            // Simple lossy WebP. The VP8 keyframe stores dimensions in the low 14 bits.
            assert.equal(picture.toString('ascii', 8, 16), 'WEBPVP8 ', item.file)
            assert.equal(picture.readUInt16LE(26) & 0x3fff, catalog.width, item.file)
            assert.equal(picture.readUInt16LE(28) & 0x3fff, catalog.height, item.file)
            assert.equal(createHash('sha256').update(picture).digest('hex'), item.sha256)
            assert.ok(!seen.has(item.sha256))
            seen.add(item.sha256)
            assert.ok(item.leftPx >= 0 && item.leftPx + item.widthPx <= catalog.width)
            assert.ok(item.topPercent >= 0 && item.bottomPercent <= 100)
            assert.ok(item.bottomPercent - item.topPercent >= 55)
            assert.ok(item.bottomPercent - item.topPercent <= 60)
        }
    })
}
