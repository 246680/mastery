import { build } from 'esbuild'
import fs from 'node:fs'
import path from 'node:path'
const dest = '../app/src/main/assets/'
fs.mkdirSync(dest, {recursive:true})
const output = await build({entryPoints:['view.js'],bundle:true,minify:true,metafile:true,
  outfile:dest+'map.js',target:'chrome80',legalComments:'inline'})
const included = new Set()
for (const file of Object.keys(Object.values(output.metafile.outputs)[0].inputs)) {
  if (!file.includes('node_modules/')) continue
  const dir = file.split('/').slice(0,2).join('/')
  included.add(dir)
}
let text=''
for(const dir of [...included].sort()){
  const name = fs.readdirSync(dir).find(f=>/^licen[cs]e/i.test(f))
  if (!name) throw Error('License missing '+dir)
  text += dir+' '+JSON.parse(fs.readFileSync(dir+'/package.json')).version+'\n'+fs.readFileSync(path.join(dir,name),'utf8')+'\n'
}
fs.writeFileSync(dest+'map-licenses.txt',text)

// A standalone offline renderer. No file access, native bridge or remote fonts.
const katex = 'node_modules/katex/'
const read = file => fs.readFileSync(katex + file, 'utf8')
const css = read('dist/katex.min.css').replace(/src:url\((fonts\/[^)]+\.woff2)\)[^}]+/g,
  (_, font) => 'src:url(data:font/woff2;base64,' +
    fs.readFileSync(katex + 'dist/' + font).toString('base64') + ') format("woff2")')
const math = await build({entryPoints:['math.js'],bundle:true,minify:true,write:false,target:'chrome80'})
fs.writeFileSync(dest + 'math.html', [
  '<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">',
  '<meta http-equiv="Content-Security-Policy" content="default-src \'none\'; style-src \'unsafe-inline\'; script-src \'unsafe-inline\'; font-src data:">',
  '<style>',css,'body{margin:0;color:#193d38;background:#fff;white-space:pre-wrap;overflow-wrap:anywhere;line-height:1.6}.katex{font-size:1.08em}.katex-display{overflow:auto;margin:6px 0}</style>',
  '<body><main></main><script>', math.outputFiles[0].text, '\n</script></body>'
].join(''))
fs.appendFileSync(dest+'map-licenses.txt', 'KaTeX ' + JSON.parse(read('package.json')).version + '\n' + read('LICENSE') + '\n')
