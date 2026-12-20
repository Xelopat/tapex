import test from 'node:test'
import assert from 'node:assert/strict'
import {bookmarkNeighbors,quoteUndoIndex} from '../../app/src/main/assets/bookmark-navigation.js'

const mark=(index,offset,cfi)=>({position:{index,offset,cfi}})
const phrase=n=>mark(1,.4,'epubcfi(/6/4!/4/2/1:'+n+')')

test('bookmarks follow text order, even within a page, without changing insertion order',()=>{
    const a=phrase(2),b=phrase(10),c=phrase(18),list=[c,a,b]
    assert.deepEqual(bookmarkNeighbors(list,b.position,3),[a,c])
    assert.deepEqual(list,[c,a,b])
    const page=mark(1,.4,'epubcfi(/6/4!/4/2,/1:10,/1:32)')
    assert.deepEqual(bookmarkNeighbors(list,page.position,3),[a,c])
})

test('lost and invalid locations are skipped and navigation stops at either end',()=>{
    const a=mark(0,0),b=mark(3,.8)
    const list=[{...mark(1,.9),unlocated:'missing'},mark(4,0),{},mark(-1,0),b,a]
    assert.deepEqual(bookmarkNeighbors(list,a.position,4),[undefined,b])
    assert.deepEqual(bookmarkNeighbors(list,b.position,4),[a,undefined])
    assert.deepEqual(bookmarkNeighbors([],a.position,4),[undefined,undefined])
})

test('uses page and relative offsets for image books and legacy bookmarks',()=>{
    const a=mark(2,.1),b=mark(2,.8),c=mark(3,0)
    assert.deepEqual(bookmarkNeighbors([b,c,a],mark(2,.5).position,4),[a,b])
    assert.deepEqual(bookmarkNeighbors([c,a,b],mark(2,.8).position,4),[a,c])
})

test('undo targets the newly created quote even after reordering and protects edits',()=>{
    const created={noteId:'new',quote:'Same text'}
    const old={...created,noteId:'old'}
    assert.equal(quoteUndoIndex([old,created],created),1)
    assert.equal(quoteUndoIndex([old],created),-1)
    assert.equal(quoteUndoIndex([{...created,tags:['keep']}],created),-1)
    assert.equal(quoteUndoIndex([{...created,note:'keep'}],created),-1)
    assert.equal(quoteUndoIndex([{...created,quote:'updated'}],created),-1)
    assert.equal(quoteUndoIndex([old],{quote:'Same text'}),-1)
})
