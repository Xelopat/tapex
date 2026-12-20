import {t} from './i18n.js'

const asset=async name=>(await fetch(new URL(name,import.meta.url))).json()
const [themeData,fontCatalog]=await Promise.all([asset('./reading-palette.json'),asset('./font-catalog.json')])
const palette={...themeData.light,...themeData.dark}
export const defaults=themeData.defaults
const fonts={
    sans:[t('system_sans'),'system-ui,sans-serif'],
    serif:[t('system_serif'),'"Noto Serif",serif'],
    mono:[t('system_mono'),'monospace'],
}
const families={serif:'"Noto Serif",serif',sans:'system-ui,sans-serif',mono:'monospace'}
const downloadableFonts=fontCatalog.fonts.map(({id,name,group,legacy,weights})=>
    ({id:'catalog-'+id,name,group,legacy:legacy?id:undefined,weights}))
const downloads=new Map(downloadableFonts.map(font=>[font.id,font]))
const legacyFonts=new Map(downloadableFonts.filter(font=>font.legacy).map(font=>[font.legacy,font]))
const customFont=/^custom-[a-f0-9]{32}$/
const customBackground=/^custom-(?:dark-)?[a-f0-9]{32}$/
const solidBackground=/^color-(day|night)-([a-f0-9]{6})$/
const hasTheme=value=>Object.hasOwn(palette,value)||customBackground.test(value)||solidBackground.test(value)
export const darkTheme=value=>Object.hasOwn(themeData.dark,value)||String(value).startsWith('custom-dark-')||String(value).startsWith('color-night-')
export const appearanceCatalog={
    themes:Object.entries(palette).map(([id,[name,color,,texture]])=>({id,name:t(name),color,texture,dark:darkTheme(id)})),
    fonts:[
        ...Object.entries(fonts).map(([id,[name]])=>({id,name,group:id})),
        ...downloadableFonts.map(({id,name,group,legacy})=>({id,name,group,legacy})),
    ],
}
const ranges={font:[14,40],leading:[1.2,2],inline:[0,36],block:[0,32],indent:[0,2]}
export const layoutSettings=Object.keys(ranges)

export function normalizeOptions(values){
    const options={...defaults,...values}
    delete options.flow
    if(values.guardConfigured!==true)options.guard=false
    if(!['system','up-next','down-next'].includes(options.volumeKeys))options.volumeKeys=defaults.volumeKeys
    options.volumeHoldScroll=options.volumeHoldScroll===true
    if(!['standard','left','right'].includes(options.tapZones))options.tapZones=defaults.tapZones
    const minTapWidth=15,maxTapTotal=80
    for(const key of ['tapZoneLeftWidth','tapZoneRightWidth']){
        const width=Number(values[key]??values.tapZoneWidth??defaults[key])
        options[key]=Number.isFinite(width)?Math.min(maxTapTotal-minTapWidth,Math.max(minTapWidth,Math.round(width))):defaults[key]
    }
    options.tapZoneRightWidth=Math.min(options.tapZoneRightWidth,maxTapTotal-options.tapZoneLeftWidth)
    // Older versions scaled the two regular widths when one-handed controls were used.
    const handWidth=(key,legacy)=>{
        const value=Number(values[key]??legacy)
        return Number.isFinite(value)?Math.min(70,Math.max(10,Math.round(value))):defaults[key]
    }
    options.tapZoneNextWidth=handWidth('tapZoneNextWidth',options.tapZoneRightWidth*.75)
    options.tapZonePreviousWidth=Math.min(80-options.tapZoneNextWidth,
        handWidth('tapZonePreviousWidth',options.tapZoneLeftWidth*.5625))
    delete options.tapZoneWidth
    if(!['off','hold','motion'].includes(options.penScroll))options.penScroll=defaults.penScroll
    const holdSpeed=Number(options.penHoldSpeed??defaults.penHoldSpeed)
    options.penHoldSpeed=Number.isFinite(holdSpeed)?Math.min(480,Math.max(40,Math.round(holdSpeed/10)*10)):defaults.penHoldSpeed
    const motionSensitivity=Number(options.penMotionSensitivity??defaults.penMotionSensitivity)
    options.penMotionSensitivity=Number.isFinite(motionSensitivity)?Math.min(250,Math.max(50,Math.round(motionSensitivity/25)*25)):defaults.penMotionSensitivity
    options.systemSelection=options.systemSelection===true
    options.keepScreenOn=options.keepScreenOn===true
    for(const key of ['hideStatusBar','hideNavigationBar'])
        options[key]=(values[key]??values.hideSystemBars)===true
    delete options.hideSystemBars
    options.hyphenation=options.hyphenation===true
    options.chapterMarks=options.chapterMarks===true
    if(!['pages','percent','hidden'].includes(options.progressDisplay))options.progressDisplay=defaults.progressDisplay
    for(const key of ['textColorDay','textColorNight']){
        if(!/^#[\da-f]{6}$/i.test(options[key]))options[key]=null
    }
    for(const key of ['themeDarkAt','themeLightAt']){
        const time=options[key]
        if(!Number.isInteger(time)||time<0||time>=1440)options[key]=defaults[key]
    }
    options.themeScheduleEnabled=options.themeScheduleEnabled===true&&options.themeDarkAt!==options.themeLightAt
    const returnSeconds=Number(options.returnSeconds??defaults.returnSeconds)
    options.returnSeconds=Number.isFinite(returnSeconds)?Math.min(300,Math.max(0,Math.round(returnSeconds/15)*15)):defaults.returnSeconds
    const scrollScreens=Number(options.returnScrollScreens??defaults.returnScrollScreens)
    options.returnScrollScreens=Number.isFinite(scrollScreens)?Math.min(3,Math.max(1,Math.round(scrollScreens*2)/2)):defaults.returnScrollScreens
    for(const [field,[min,max]] of Object.entries(ranges)){
        const value=Number(options[field]??defaults[field])
        options[field]=Number.isFinite(value)?Math.min(max,Math.max(min,value)):defaults[field]
    }
    if(!hasTheme(options.theme))options.theme=defaults.theme
    if(!hasTheme(options.dayTheme)||darkTheme(options.dayTheme))options.dayTheme=defaults.dayTheme
    if(!hasTheme(options.nightTheme)||!darkTheme(options.nightTheme))options.nightTheme=defaults.nightTheme
    if(darkTheme(options.theme))options.nightTheme=options.theme
    else options.dayTheme=options.theme
    if(!Object.hasOwn(fonts,options.face)&&!downloads.has(options.face)&&!legacyFonts.has(options.face)&&
        !customFont.test(options.face))options.face=defaults.face
    return options
}
const mediaUrl=(path)=>'url("'+location.origin+'/'+path+'")'
export function backgroundStyle(theme){
    const solid=solidBackground.exec(theme)
    if(solid){
        const channels=solid[2].match(/../g).map(hex=>parseInt(hex,16)/255)
        const luminance=channels.map(v=>v<=.04045?v/12.92:((v+.055)/1.055)**2.4)
        const dark=luminance[0]*.2126+luminance[1]*.7152+luminance[2]*.0722<.179
        return {paper:'#'+solid[2],ink:dark?'#ffffff':'#000000',image:'none',repeat:'repeat',size:'auto',dark}
    }
    const dark=darkTheme(theme)
    if(customBackground.test(theme)){
        const [paper,ink,tint]=themeData.custom[dark?'dark':'light']
        const image='linear-gradient('+tint+','+tint+'),'+mediaUrl('reading-media/background-'+theme)
        return {paper,ink,image,repeat:'no-repeat',size:'cover',dark}
    }
    const [,paper,ink,texture]=palette[theme]||palette.paper
    return {paper,ink,image:texture?mediaUrl('textures/'+texture+'.png'):'none',repeat:'repeat',size:'auto',dark}
}
export function fontStyle(face){
    if(Object.hasOwn(fonts,face))return {family:fonts[face][1],rule:''}
    const legacy=legacyFonts.get(face)
    if(legacy)return {family:families[legacy.group],rule:''}
    const download=downloads.get(face)
    if(!download&&!customFont.test(face))return {family:families.sans,rule:''}
    const path='reading-media/font-'+face
    return {
        family:'"pochitay Book",'+(download?families[download.group]:'serif'),
        rule:'@font-face{font-family:"pochitay Book";src:'+mediaUrl(path)+';font-display:swap;'+
            (download?.weights?'font-weight:'+download.weights+';':'')+'}',
    }
}
const prose='p:not(:is(.readex-illustration-line,.poem p,.stanza p,.verse p,.epigraph p,.cite p,.title p,.subtitle,.text-author,.date,blockquote p,li p,td p,th p,figcaption p))'
export function readerCss(settings,scroll,stageBackground=false){
    const {paper,ink,image,repeat,size,dark}=backgroundStyle(settings.theme)
    const textColor=settings[darkTheme(settings.theme)?'textColorNight':'textColorDay']
    const {family,rule}=fontStyle(settings.face)
    const paragraphLines=scroll?2:1
    const hyphens=settings.hyphenation?'auto':'manual'
    const backdrop=stageBackground?'background:transparent!important;':
        'background-color:'+paper+'!important;background-image:'+image+'!important;background-size:'+size+
        '!important;background-position:center!important;background-repeat:'+repeat+'!important;'
    return rule+'html,body{-webkit-text-size-adjust:none!important;text-size-adjust:none!important} html{background:transparent!important;color-scheme:'+(dark?'dark':'light')+'} body{'+backdrop+'color:'+(textColor||ink)+'!important}'+
        (dark||textColor?'body :is(p,div,section,article,main,h1,h2,h3,h4,h5,h6,li,dt,dd,td,th,blockquote,pre,span,em,strong,b,i,small,sup,sub,code,figcaption,label):not(:is(svg *,math *)){color:inherit!important}':'')+
        (dark?'body a:link,body a:visited{color:#a9d1e5!important}':'')+
        'body{font-family:'+family+'!important;font-size:'+settings.font+'px!important;line-height:'+settings.leading+'!important;overflow-wrap:anywhere;'+
        (scroll?'box-sizing:border-box!important;position:static!important;min-width:0!important;width:auto!important;max-width:100%!important;min-height:0!important;height:auto!important;margin:0!important;padding:'+settings.block+'px '+settings.inline+'px!important;':'')+'}'+
        (rule?'body :is(p,li,blockquote,h1,h2,h3,h4,h5,h6,td,th):not(:is(pre *,code *)){font-family:'+family+'!important}':'')+
        'p,li,blockquote,pre{orphans:'+paragraphLines+';widows:'+paragraphLines+';break-inside:auto!important}'+
        prose+'{text-indent:'+settings.indent+'em!important;margin-block:0 .28em!important;'+
        'text-align:'+(settings.align==='start'?'start':'justify')+'!important;text-align-last:start!important;'+
        'word-spacing:normal!important;white-space:normal!important;hyphens:'+hyphens+'!important;-webkit-hyphens:'+hyphens+'!important;hyphenate-limit-chars:6 3 3;}'+
        // Give WebView a leading text fragment for the selection handle while keeping the paragraph indent.
        `:where(${prose}:not(:empty,:has(> :is(img,svg,video,picture):only-child)))::before{content:"\\2002\\2002";white-space:pre;margin-inline-start:-1em;letter-spacing:0;word-spacing:0}`+
        'img,svg,video,table{max-inline-size:100%!important} img{height:auto}'+
        '.readex-illustration-line{box-sizing:border-box!important;text-indent:0!important;text-align:center!important;'+
        'margin-inline:auto!important;max-inline-size:100%!important;break-inside:avoid}'+
        'p.readex-illustration-line{margin-block:0 .28em!important}'+
        '.readex-illustration-line::before{content:none!important}'+
        '.readex-illustration{display:block!important;float:none!important;position:static!important;box-sizing:border-box!important;'+
        'margin-inline:auto!important;max-inline-size:100%!important;height:auto!important;break-inside:avoid}'+
        'pre{white-space:pre-wrap!important;overflow-wrap:anywhere} td,th{overflow-wrap:anywhere;word-break:normal}'
}
