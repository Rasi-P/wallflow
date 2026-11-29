export type UiThemePreference = 'system' | 'light' | 'dark'

// Keep the preference already saved by mobile WALLFLOW.
const storageKey = 'wallflow:mobile-theme'
let preference: UiThemePreference = 'system'
let apply: () => void = () => {}

export function readUiThemePreference(value: unknown): UiThemePreference {
  return value === 'light' || value === 'dark' ? value : 'system'
}

export function resolveUiTheme(value: UiThemePreference, systemDark: boolean): 'dark' | 'light' {
  return value === 'system' ? (systemDark ? 'dark' : 'light') : value
}

export function getUiThemePreference() { return preference }

export function setUiThemePreference(value: unknown) {
  preference = readUiThemePreference(value)
  try { localStorage.setItem(storageKey, preference) } catch { /* Keep the choice for this view. */ }
  apply()
}

export function installUiTheme(onPreference: (preference: UiThemePreference) => void) {
  const scheme = window.matchMedia('(prefers-color-scheme: dark)')
  function readStorage() {
    try { preference = readUiThemePreference(localStorage.getItem(storageKey)) } catch { /* Storage can be disabled. */ }
  }
  apply = () => {
    const theme = resolveUiTheme(preference, scheme.matches)
    document.documentElement.dataset.wallTheme = theme
    document.querySelector('meta[name="theme-color"]')?.setAttribute('content', theme === 'dark' ? '#1d1a17' : '#f1eee7')
    onPreference(preference)
  }
  readStorage()
  apply()
  scheme.addEventListener('change', apply)
  window.addEventListener('storage', (event) => {
    if (event.key === storageKey || event.key === null) { readStorage(); apply() }
  })
}
