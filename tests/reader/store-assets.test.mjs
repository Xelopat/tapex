import test from 'node:test'
import assert from 'node:assert/strict'
import {readFileSync, readdirSync} from 'node:fs'

const root = new URL('../../', import.meta.url)
const read = path => readFileSync(new URL(path, root))
const names = path => readdirSync(new URL(path, root)).sort()
const assets = 'app/src/main/assets/'

test('English store gallery has one matching emulator capture for each slide', () => {
    const slides = names('store/media/en/')
    assert.equal(slides.length, 8)
    assert.deepEqual(slides, names('store/media/ru/'))
    for (const [i, file] of slides.entries()) {
        assert.ok(file.startsWith(String(i + 1).padStart(2, '0') + '-'))
        const screenshot = read('store/screens/en/' + file.slice(3, -4) + '.png')
        assert.deepEqual([screenshot.readUInt32BE(16), screenshot.readUInt32BE(20)], [720, 1560])
        assert.ok(!read('store/media/en/' + file).equals(read('store/media/ru/' + file)))
    }
})

test('bundled notices open from the license list and cover every Google client module', () => {
    const entries = read('app/src/main/java/ru/readex/reader/ThirdPartyLicenses.java').toString()
    for (const [, path] of entries.matchAll(/"((?:licenses|vendor)\/[^"]+)"/g)) {
        const base = path.startsWith('licenses/S-Pen-') ? 'third_party/spen-remote-open/assets/' : assets
        assert.ok(read(base + path).length > 0, path)
    }
    for (const file of names(assets + 'licenses/')) assert.ok(entries.includes('licenses/' + file), file)
    const google = read(assets + 'licenses/Google-Play.txt').toString()
    const tapex = read(assets + 'licenses/Pochitay-NOTICE.txt').toString()
    assert.ok(tapex.includes('Additional permission under GNU GPL version 3 section 7'))
    assert.ok(tapex.includes('optional synchronization with Google Drive'))
    assert.ok(tapex.includes('Google-Play.txt'))
    const notices = read(assets + 'licenses/Google-Third-Party.txt').toString()
    const modules = [...google.matchAll(/^com\.google\.android\.gms:([\w-]+):([\d.]+)/gm)]
    assert.ok(modules.length > 0)
    for (const [, artifact, version] of modules) assert.ok(notices.includes(artifact + '-' + version + '.aar'))
})
