import { shallowRef, watch } from 'vue'

/** 登錄視窗的合計由 BFF 試算。draft 回傳 null 表示尚無可試算的輸入。 */
export function useLentSharesPreview(draft, request, delay = 150) {
  const preview = shallowRef(null)
  // draft 每次回傳新物件，任何輸入變動都立即清掉舊合計並取消前一次請求。
  watch(draft, (sent, _, onCleanup) => {
    preview.value = sent && { pending: true }
    if (!sent) return
    const controller = new AbortController()
    const { signal } = controller
    const timer = setTimeout(async () => {
      try {
        const { combinedShares } = await request(sent, { signal })
        if (!signal.aborted) preview.value = { combinedShares }
      } catch {
        if (!signal.aborted) preview.value = { failed: true }
      }
    }, delay)
    onCleanup(() => {
      clearTimeout(timer)
      controller.abort()
    })
  }, { flush: 'sync', immediate: true })
  return preview
}
