import assert from 'node:assert/strict'
import test from 'node:test'
import {
  clearCheckoutIdempotencyKey,
  resolveCheckoutIdempotencyKey
} from '../src/utils/checkoutIdempotency.js'

function memoryStorage() {
  const map = new Map()
  return {
    getItem: key => (map.has(key) ? map.get(key) : null),
    setItem: (key, value) => map.set(key, String(value)),
    removeItem: key => map.delete(key)
  }
}

function blockedStorage() {
  const denied = () => {
    throw new Error('SecurityError')
  }
  return { getItem: denied, setItem: denied, removeItem: denied }
}

test('same checkout intent reuses the idempotency key across retries', () => {
  const storage = memoryStorage()
  const first = resolveCheckoutIdempotencyKey('intent-A', storage)
  const retry = resolveCheckoutIdempotencyKey('intent-A', storage)
  assert.equal(retry, first)
})

test('changed checkout intent gets a new key', () => {
  const storage = memoryStorage()
  const first = resolveCheckoutIdempotencyKey('intent-A', storage)
  const changed = resolveCheckoutIdempotencyKey('intent-B', storage)
  assert.notEqual(changed, first)
})

test('successful checkout clears the stored key', () => {
  const storage = memoryStorage()
  const first = resolveCheckoutIdempotencyKey('intent-A', storage)
  clearCheckoutIdempotencyKey(storage)
  const next = resolveCheckoutIdempotencyKey('intent-A', storage)
  assert.notEqual(next, first)
})

test('corrupted local value falls back to a new key', () => {
  const storage = memoryStorage()
  storage.setItem('mall.checkout.idem', '{not-json')
  const key = resolveCheckoutIdempotencyKey('intent-A', storage)
  assert.equal(typeof key, 'string')
  assert.ok(key.length > 0)
})

test('missing storage still returns a key', () => {
  const key = resolveCheckoutIdempotencyKey('intent-A', null)
  assert.equal(typeof key, 'string')
  assert.ok(key.length > 0)
})

test('blocked storage degrades to memory without breaking retries', () => {
  const storage = blockedStorage()
  const first = resolveCheckoutIdempotencyKey('blocked-intent', storage)
  const retry = resolveCheckoutIdempotencyKey('blocked-intent', storage)
  assert.equal(retry, first)
  assert.doesNotThrow(() => clearCheckoutIdempotencyKey(storage))
})

test('denied global sessionStorage access does not throw', () => {
  const descriptor = Object.getOwnPropertyDescriptor(globalThis, 'sessionStorage')
  try {
    Object.defineProperty(globalThis, 'sessionStorage', {
      configurable: true,
      get() {
        throw new Error('SecurityError')
      }
    })
    assert.doesNotThrow(() => resolveCheckoutIdempotencyKey('global-blocked'))
    assert.doesNotThrow(() => clearCheckoutIdempotencyKey())
  } finally {
    if (descriptor) {
      Object.defineProperty(globalThis, 'sessionStorage', descriptor)
    } else {
      delete globalThis.sessionStorage
    }
  }
})
