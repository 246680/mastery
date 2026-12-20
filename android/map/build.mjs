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
