// node store/tablet-layout.cjs
// The phone and tablet galleries use the same portrait canvas in RuStore.
const {createCanvas,loadImage,GlobalFonts}=require('../.local/store-layout/node_modules/@napi-rs/canvas')
const fs=require('node:fs'),path=require('node:path')
const dir=path.join(__dirname,'media','ru-tablet')
const src=path.join(__dirname,'screens','tablet')
const cards=[
 ['01-library','Книги и серии','на одной полке','portrait-library'],
 ['02-page','Читайте в дороге','без интернета','portrait-page'],
 ['03-sync','Синхронизация','через Google Диск','portrait-sync'],
 ['04-dictionary','Перевод слова','и пример из книги','portrait-card'],
 ['05-zones','Выбирайте ширину','зон перелистывания','portrait-zones'],
 ['06-landscape','Полка и книга','в альбомном режиме','landscape-library','landscape-page']
]
for(const [file,family] of [['georgia.ttf','TapexText'],['georgiai.ttf','TapexItalic']])
 if(!GlobalFonts.registerFromPath(path.join(process.env.WINDIR||'C:/Windows','Fonts',file),family))throw Error(file)
function line(p,value,y,color,font){
 p.fillStyle=color;p.textAlign='center'
 let size=88
 do{p.font=size--+'px '+font}while(p.measureText(value).width>972)
 p.fillText(value,540,y)
}
async function screen(p,file,y,width,height){
 const shot=await loadImage(path.join(src,file+'.png'))
 if(shot.width*height!==shot.height*width)throw Error('Aspect ratio '+file)
 const x=(1080-width)/2
 p.save()
 p.shadowColor='#070d2f3d';p.shadowOffsetY=25;p.shadowBlur=42
 p.fillStyle='#141628';p.beginPath();p.roundRect(x-9,y-9,width+18,height+18,36);p.fill()
 p.strokeStyle='#ffffff40';p.lineWidth=2;p.stroke()
 p.restore()
 p.save();p.beginPath();p.roundRect(x,y,width,height,27);p.clip()
 p.drawImage(shot,x,y,width,height);p.restore()
}
async function render(){
 fs.mkdirSync(dir,{recursive:true})
 const grid=createCanvas(870,1005),ctx=grid.getContext('2d')
 ctx.fillStyle='#eeede9';ctx.fillRect(0,0,870,1005)
 for(const [i,[name,title,caption,first,second]] of cards.entries()){
  const c=createCanvas(1080,1920),p=c.getContext('2d')
  p.imageSmoothingQuality='high';p.fillStyle='#262844';p.fillRect(0,0,1080,1920)
  line(p,title,151,'#FFF1D8','TapexText')
  line(p,caption,255,'#d9dbf2','TapexItalic')
  if(second){
   await screen(p,first,338,992,744)
   await screen(p,second,1124,992,744)
  }else await screen(p,first,380,990,1320)
  const jpg=c.toBuffer('image/jpeg',96)
  if(jpg.length>5000000)throw Error(name)
  fs.writeFileSync(path.join(dir,name+'.jpg'),jpg)
  ctx.drawImage(c,15+(i%3)*285,15+Math.floor(i/3)*495,270,480)
 }
 fs.writeFileSync(path.join(dir,'../preview-ru-tablet.jpg'),grid.toBuffer('image/jpeg',95))
}
render().catch(err=>{console.error(err);process.exitCode=1})
