export async function resolve(specifier, context, nextResolve) {
  if (specifier === 'react') {
    return { url: new URL('./react-shim.mjs', import.meta.url).href, shortCircuit: true }
  }
  if (specifier.startsWith('.') && !specifier.endsWith('.js') && !specifier.endsWith('.mjs')) {
    try {
      return await nextResolve(specifier + '.js', context)
    } catch {
      return await nextResolve(specifier, context)
    }
  }
  return nextResolve(specifier, context)
}
