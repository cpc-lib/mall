const STORAGE_KEY = 'mall.checkout.idem'
const memory = new Map()

function newKey() {
  if (globalThis.crypto?.randomUUID) return globalThis.crypto.randomUUID()
  return `${Date.now()}-${Math.random().toString(16).slice(2)}`
}

/**
 * 解析可用的会话存储：隐私模式或禁用 Cookie 时，读取 sessionStorage 本身会抛 SecurityError。
 */
function usableStorage(candidate) {
  try {
    const storage = candidate === undefined ? globalThis.sessionStorage : candidate
    if (storage
      && typeof storage.getItem === 'function'
      && typeof storage.setItem === 'function'
      && typeof storage.removeItem === 'function') {
      return storage
    }
  } catch {
    // 访问被拒绝时降级为页面内存
  }
  return null
}

function read(storage) {
  if (storage) {
    try {
      const value = storage.getItem(STORAGE_KEY)
      if (value !== null) return value
    } catch {
      // 读取失败时尝试内存值
    }
  }
  return memory.has(STORAGE_KEY) ? memory.get(STORAGE_KEY) : null
}

function save(storage, value) {
  // 内存始终镜像，存储读写异常时重试仍能复用同一幂等键。
  memory.set(STORAGE_KEY, value)
  if (storage) {
    try {
      storage.setItem(STORAGE_KEY, value)
    } catch {
      // 写入失败仅保留内存值
    }
  }
}

/**
 * 一次结算意图一个幂等键：fingerprint 不变时重试复用，变化时重新生成。
 * 存储不可用时降级为页面内存，不阻断下单。
 */
export function resolveCheckoutIdempotencyKey(fingerprint, candidate) {
  const storage = usableStorage(candidate)
  const saved = read(storage)
  if (saved) {
    try {
      const entry = JSON.parse(saved)
      if (entry && entry.fingerprint === fingerprint && entry.key) return entry.key
    } catch {
      // 本地值损坏时按新的结算意图处理
    }
  }
  const key = newKey()
  save(storage, JSON.stringify({ fingerprint, key }))
  return key
}

export function clearCheckoutIdempotencyKey(candidate) {
  memory.delete(STORAGE_KEY)
  const storage = usableStorage(candidate)
  if (storage) {
    try {
      storage.removeItem(STORAGE_KEY)
    } catch {
      // 清理失败不影响下单流程
    }
  }
}
