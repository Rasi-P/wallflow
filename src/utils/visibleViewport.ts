type Viewport = Pick<VisualViewport, 'height' | 'offsetTop' | 'scale'>

// Ignore pinch zoom and small changes in browser chrome. In a WebView which
// resizes the layout viewport, CSS already has the available height.
export function keyboardViewport(viewport: Viewport, layoutHeight: number) {
  if (Math.abs(viewport.scale - 1) > 0.01 || viewport.height <= 0 || layoutHeight - viewport.height < 64) return null
  return { height: viewport.height, top: Math.max(0, Math.min(viewport.offsetTop, layoutHeight - viewport.height)) }
}

function revealField(field: HTMLElement, visibleTop: number, visibleHeight: number) {
  for (let scroller = field.parentElement; scroller && scroller !== document.body; scroller = scroller.parentElement) {
    if (scroller.scrollHeight <= scroller.clientHeight || !['auto', 'scroll'].includes(getComputedStyle(scroller).overflowY)) continue
    const scrollBox = scroller.getBoundingClientRect()
    const stickyHeader = scroller.querySelector<HTMLElement>(':scope > .modal-header')
    const headerBottom = stickyHeader && getComputedStyle(stickyHeader).position === 'sticky'
      ? stickyHeader.getBoundingClientRect().bottom : scrollBox.top
    const top = Math.max(visibleTop, scrollBox.top, headerBottom) + 7
    const bottom = Math.min(visibleTop + visibleHeight, scrollBox.bottom) - 8
    const box = field.getBoundingClientRect()
    if (box.top < top || box.height > bottom - top) scroller.scrollTop += box.top - top
    else if (box.bottom > bottom) scroller.scrollTop += box.bottom - bottom
  }
}

export function installVisibleViewport() {
  const viewport = window.visualViewport
  if (!viewport) return
  const root = document.documentElement
  let frame = 0
  let reveal = 0
  const measure = () => {
    frame = 0
    const focus = document.activeElement
    const editable = focus instanceof HTMLElement && (focus.isContentEditable ||
      focus.matches('textarea, select, input:not([type="checkbox"], [type="radio"], [type="button"], [type="file"])'))
    const visible = editable && keyboardViewport(viewport, root.clientHeight)
    if (!visible) {
      root.removeAttribute('data-keyboard-viewport')
      root.style.removeProperty('--visible-viewport-top')
      root.style.removeProperty('--visible-viewport-height')
      return
    }
    root.style.setProperty('--visible-viewport-top', `${visible.top}px`)
    root.style.setProperty('--visible-viewport-height', `${visible.height}px`)
    root.setAttribute('data-keyboard-viewport', '')
    window.cancelAnimationFrame(reveal)
    // Let the dialog settle after its height changes before scrolling inside it.
    reveal = window.requestAnimationFrame(() => {
      if (document.activeElement === focus && root.hasAttribute('data-keyboard-viewport')) revealField(focus, visible.top, visible.height)
    })
  }
  function schedule() { if (!frame) frame = window.requestAnimationFrame(measure) }
  viewport.addEventListener('resize', schedule)
  viewport.addEventListener('scroll', schedule)
  window.addEventListener('resize', schedule)
  window.addEventListener('pageshow', schedule)
  document.addEventListener('focusin', schedule)
  document.addEventListener('focusout', schedule)
}
