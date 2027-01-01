import renderMathInElement from 'katex/contrib/auto-render'

window.showExercise = text => {
  const root = document.querySelector('main')
  root.textContent = text
  renderMathInElement(root, {
    delimiters: [
      {left:'$$',right:'$$',display:true},
      {left:'\\[',right:'\\]',display:true},
      {left:'\\(',right:'\\)',display:false},
      {left:'$',right:'$',display:false}
    ],
    trust:false, throwOnError:false, maxExpand:250, maxSize:8
  })
  const resize = () => { document.title = 'math:' + Math.ceil(root.getBoundingClientRect().height) }
  resize()
  document.fonts.ready.then(resize)
  if (window.ResizeObserver) new ResizeObserver(resize).observe(root)
}
