import {Markmap} from 'markmap-view'
const signal = key => { document.title = 'map:'+key+':'+Date.now() }
function safe({title,index,children,collapsed}) {
  const text=document.createElement('span')
  text.textContent=title
  return {content:index==null ? text.innerHTML : '<span data-index="'+Number(index)+'">'+text.innerHTML+'</span>',
    payload:{fold:collapsed ? 1 : 0}, children:(children||[]).map(safe)}
}
const svg=document.querySelector('svg')
const map=new Markmap(svg,{duration:100,maxWidth:205,spacingVertical:10,spacingHorizontal:36,
  color:n=>['#16695c','#286589','#9b562a','#724aa0'][n.state.depth%4]})
// WebView can start layout before the SVG viewport has intrinsic dimensions.
map.zoom.extent(()=>[[0,0],[svg.clientWidth,svg.clientHeight]])
map.zoom.interpolate((a,b)=>t=>a.map((v,i)=>v*(1-t)+b[i]*t))
function visible(){
  const viewport=svg.getBoundingClientRect()
  return [...svg.querySelectorAll('[data-index]')].some(node=>{
    const r=node.getBoundingClientRect()
    return r.width>0 && r.height>0 && r.right>0 && r.bottom>0 &&
      r.left<viewport.width && r.top<viewport.height
  })
}
svg.addEventListener('click',e=>{
  const target=e.target.closest('[data-index]')
  if(target)signal(target.dataset.index)
})
window.draw=async data=>{
  while(!innerWidth || !innerHeight)await new Promise(requestAnimationFrame)
  svg.style.width=innerWidth+'px'
  svg.style.height=innerHeight+'px'
  await map.setData(safe(data))
  await map.fit()
  if(visible())signal('ready')
}
window.control=async cmd=>{
  if(cmd==='fit')return map.fit()
  if(cmd==='zoom')return map.rescale(1.45)
  const root=map.state.data
  const fold=cmd==='fold'
  function set(n){
    n.payload={...n.payload,fold:fold && n!==root ? 1:0}
    n.children.forEach(set)
  }
  set(root)
  await map.renderData()
  await map.fit()
  if(cmd==='fold' || visible())signal(cmd)
}
