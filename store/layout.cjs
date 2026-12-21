// npm install --prefix .local/store-layout --ignore-scripts @napi-rs/canvas@0.1.80
// node store/layout.cjs
const {createCanvas, loadImage, GlobalFonts}=require('../.local/store-layout/node_modules/@napi-rs/canvas')
const fs=require('node:fs'),path=require('node:path')
const src=path.join(__dirname,'../site/tapex')
const out=path.join(__dirname,'media')
fs.mkdirSync(out,{recursive:true})
for (const [file,family] of [['georgia.ttf','TapexText'],['georgiai.ttf','TapexItalic']])
 if(!GlobalFonts.registerFromPath(path.join(process.env.WINDIR||'C:/Windows','Fonts',file),family))throw Error(file)
const slides=[
 ['library','Книги и серии','на одной полке','Books and series','on one shelf'],
 ['page','Читайте в дороге','без интернета','Read on the go','even offline'],
 ['sync','Синхронизация','через Google Диск','Sync your reading','with Google Drive'],
 ['dictionary','Перевод слова','и пример из книги','Build your dictionary','as you read'],
 ['type','Выбирайте шрифт','и размер текста','Choose your font','and text size'],
 ['guide-read','Слушайте книгу','с текущей страницы','Listen from where','you left off'],
 ['guide-quote','Оставляйте заметки','прямо в книге','Add notes','as you read'],
 ['quote','Превращайте цитаты','в открытки','Turn a quote','into a card']
]
const ink='#262844',cream='#FFF1D8',lavender='#d9dbf2'
function line(ctx,s,x,y,color,size,font,max,align='center'){
 ctx.fillStyle=color;ctx.textAlign=align
 do{ctx.font=size+'px '+font;size--}while(ctx.measureText(s).width>max)
 ctx.fillText(s,x,y)
}
function canvas(w,h,background){
 const c=createCanvas(w,h),p=c.getContext('2d')
 p.fillStyle=background;p.fillRect(0,0,w,h);p.imageSmoothingQuality='high'
 return p
}
function rgb(p,file){
 const data=p.canvas.toBuffer('image/jpeg',96)
 if(data.length>3000000) throw Error('Oversize '+file)
 fs.writeFileSync(file,data)
}
async function render(){
 // Translate the site's CSS RGBA hex values for the SVG rasterizer.
 const illustration=fs.readFileSync(path.join(src,'lighthouse.svg'),'utf8').replace(/fill="(#[0-9a-f]{6})([0-9a-f]{2})"/gi,
  (_,rgb,alpha)=>'fill="'+rgb+'" fill-opacity="'+parseInt(alpha,16)/255+'"')
 const lighthouse=await loadImage(Buffer.from(illustration))
 const icon=await loadImage(path.join(src,'icon.png'))
 const iconCanvas=canvas(512,512,lavender);iconCanvas.drawImage(icon,0,0)
 fs.writeFileSync(path.join(out,'icon.png'),iconCanvas.canvas.toBuffer('image/png'))
 rgb(iconCanvas,path.join(out,'icon.jpg'))
 const feature=canvas(1024,500,ink)
 feature.drawImage(lighthouse,520,64,431,363)
 line(feature,'Tapex',107,229,cream,134,'TapexText',414,'left')
 line(feature,'Reader',199,352,lavender,89,'TapexItalic',287,'left')
 rgb(feature,path.join(out,'feature.jpg'))
 for(const locale of ['ru','en']){
  const dir=path.join(out,locale);fs.mkdirSync(dir,{recursive:true})
  const grid=canvas(4*270+5*15,2*480+3*15,'#eeede9')
  for(const [i,[asset,title,caption,eng,sub]] of slides.entries()){
   const p=canvas(1080,1920,ink)
   const image=await loadImage(locale==='en'
    ?path.join(__dirname,'screens','en',asset+'.png')
    :['sync','dictionary'].includes(asset)
    ?path.join(__dirname,'screens',asset+'.png'):path.join(src,asset+'.webp'))
   if(image.width!==720||image.height!==1560)throw Error(asset)
   const width=720,height=1560,top=306,x=(1080-width)/2
   p.save()
   p.shadowColor='#070d2f3d';p.shadowOffsetY=25;p.shadowBlur=42
   p.fillStyle='#141628';p.beginPath();p.roundRect(x-9,top-9,width+18,height+18,51);p.fill()
   p.strokeStyle='#ffffff40';p.lineWidth=2;p.stroke()
   p.restore()
   p.save();p.beginPath();p.roundRect(x,top,width,height,43);p.clip();p.drawImage(image,x,top);p.restore()
   line(p,locale==='ru'?title:eng,540,121,cream,88,'TapexText',982)
   line(p,locale==='ru'?caption:sub,540,221,lavender,88,'TapexItalic',982)
   rgb(p,path.join(dir,String(i+1).padStart(2,'0')+'-'+asset+'.jpg'))
   grid.drawImage(p.canvas,15+(i%4)*285,15+Math.floor(i/4)*495,270,480)
  }
  rgb(grid,path.join(out,'preview-'+locale+'.jpg'))
 }
}
render().catch(e=>{console.error(e);process.exitCode=1})
