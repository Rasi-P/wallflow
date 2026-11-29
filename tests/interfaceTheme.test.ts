import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readUiThemePreference, resolveUiTheme } from '../src/utils/uiTheme.ts'
import { keyboardViewport } from '../src/utils/visibleViewport.ts'

test('the existing saved theme choices override the system and invalid values follow it', () => {
  assert.equal(readUiThemePreference(null), 'system')
  assert.equal(readUiThemePreference('unknown'), 'system')
  assert.equal(resolveUiTheme(readUiThemePreference('light'), true), 'light')
  assert.equal(resolveUiTheme(readUiThemePreference('dark'), false), 'dark')
  assert.equal(resolveUiTheme('system', true), 'dark')
  assert.equal(resolveUiTheme('system', false), 'light')
})

test('visual viewport adjustment responds to the keyboard without moving pinch-zoomed or already resized layouts', () => {
  assert.deepEqual(keyboardViewport({ height: 340, offsetTop: 80, scale: 1 }, 740), { height: 340, top: 80 })
  assert.deepEqual(keyboardViewport({ height: 340, offsetTop: -8, scale: 1 }, 740), { height: 340, top: 0 })
  assert.deepEqual(keyboardViewport({ height: 340, offsetTop: 700, scale: 1 }, 740), { height: 340, top: 400 })
  assert.equal(keyboardViewport({ height: 340, offsetTop: 80, scale: 1.4 }, 740), null)
  assert.equal(keyboardViewport({ height: 340, offsetTop: 0, scale: 1 }, 340), null)
  assert.equal(keyboardViewport({ height: 702, offsetTop: 15, scale: 1 }, 740), null)
})
