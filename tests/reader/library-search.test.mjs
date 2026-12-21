import test from 'node:test'
import assert from 'node:assert/strict'
globalThis.NodeFilter={SHOW_ELEMENT:1,SHOW_TEXT:4,SHOW_CDATA_SECTION:8}
const {phraseStart,locateLibraryPhrase}=await import('../../app/src/main/assets/reader-search.js')

test('library jump preserves offsets across formatting, spaces and soft hyphens',()=>{
    assert.deepEqual(phraseStart(['до \u00adЁж',' \n','и\u00a0дере','во'],'еж и дерево'),{node:0,offset:4})
    assert.deepEqual(phraseStart(['😀 до','м, дом'],'дом'),{node:0,offset:3})
    assert.deepEqual(phraseStart(['ababa','bac'],'ababac'),{node:0,offset:2})
    assert.equal(phraseStart(['одна фраза'],'другая'),undefined)
})

test('jump resolves to the matched spine item without destroying the reader book',async t=>{
    const nodes=['Другая','   фраза'].map(nodeValue=>({nodeValue}))
    const target={body:{}}
    const section=createDocument=>({createDocument})
    const book={sections:[section(()=>{throw Error('damaged')}),section(()=>target)],
        destroy:()=>assert.fail('must not release the reader book')}
    const range={setStart(node,x){this.start=[node,x]},setEnd(node,x){this.end=[node,x]}}
    const saved=globalThis.document
    t.after(()=>{globalThis.document=saved})
    globalThis.document={
        createElement:()=>({getCFI(index,r){
            assert.equal(this.book,book)
            assert.deepEqual(r.start,[nodes[1],3])
            assert.deepEqual(r.end,r.start)
            return 'anchor-'+index
        }}),
        createTreeWalker(){let i=0;return {nextNode:()=>nodes[i++]}},
        createRange:()=>range
    }
    assert.deepEqual(await locateLibraryPhrase(book,'фраза'),{index:1,offset:0,cfi:'anchor-1'})
    book.sections[0]={id:'other',createDocument:()=>target}
    book.sections[1].id='text/page.xhtml'
    assert.equal((await locateLibraryPhrase(book,'фраза','text/page.xhtml')).index,1)
    assert.equal(await locateLibraryPhrase(book,'отсутствует'),undefined)
})
