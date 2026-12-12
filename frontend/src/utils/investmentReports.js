const reportTags = new Set([
  'a', 'abbr', 'b', 'blockquote', 'br', 'caption', 'code', 'col', 'colgroup', 'dd', 'div', 'dl', 'dt',
  'em', 'figure', 'figcaption', 'h1', 'h2', 'h3', 'h4', 'h5', 'h6', 'hr', 'i', 'li', 'main', 'mark',
  'ol', 'p', 'pre', 's', 'section', 'small', 'span', 'strong', 'sub', 'sup', 'table', 'tbody', 'td',
  'tfoot', 'th', 'thead', 'tr', 'u', 'ul', 'wbr'
])
const reportAttributes = new Set([
  'align', 'colspan', 'dir', 'height', 'lang', 'rowspan', 'scope', 'span', 'start', 'style', 'title', 'valign', 'width'
])

export function buildReportDocument(html, doc = document) {
  const template = doc.createElement('template')
  // The template is inert while parsing. Only static report elements are placed in the iframe.
  template.innerHTML = html
  for (const element of template.content.querySelectorAll('*')) {
    if (element.namespaceURI !== 'http://www.w3.org/1999/xhtml' || !reportTags.has(element.localName)) {
      element.remove()
      continue
    }
    for (const attribute of Array.from(element.attributes)) {
      if (!reportAttributes.has(attribute.name)) element.removeAttribute(attribute.name)
    }
  }

  return `<!doctype html><html lang="zh-Hant-TW"><head><meta charset="utf-8">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'">
<meta name="viewport" content="width=device-width, initial-scale=1">
<style>body{margin:16px;color:#182233;font:15px/1.65 system-ui,sans-serif;overflow-wrap:anywhere}table{border-collapse:collapse;max-width:100%}th,td{vertical-align:top;padding:.35em .5em}pre{white-space:pre-wrap}</style>
</head><body>${template.innerHTML}</body></html>`
}

export function createInvestmentReportLoader(api, state) {
  let listRequest
  let detailRequest

  function close() {
    detailRequest?.abort()
    state.selectedId = null
    state.detail = null
    state.detailStatus = 'idle'
  }

  async function list(date) {
    listRequest?.abort()
    close()
    state.listing = null
    const request = new AbortController()
    listRequest = request
    state.listStatus = 'loading'
    try {
      const listing = await api.list(date, { signal: request.signal })
      if (request.signal.aborted) return
      if (!Array.isArray(listing?.sessions) || !Array.isArray(listing?.appendices)) {
        throw new TypeError('Invalid report listing')
      }
      state.listing = listing
      state.listStatus = 'ready'
    } catch {
      if (!request.signal.aborted) state.listStatus = 'error'
    }
  }

  async function open(id) {
    close()
    const request = new AbortController()
    detailRequest = request
    state.selectedId = id
    state.detailStatus = 'loading'
    try {
      const report = await api.detail(id, { signal: request.signal })
      if (request.signal.aborted) return
      if (report?.id !== id) throw new TypeError('Mismatched report detail')
      state.detail = report
      state.detailStatus = 'ready'
    } catch {
      if (!request.signal.aborted) state.detailStatus = 'error'
    }
  }

  function dispose() {
    listRequest?.abort()
    close()
  }

  return { list, open, close, dispose }
}
