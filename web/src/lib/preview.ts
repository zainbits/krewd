/** Whether an HTML page has scripts: a script element, an inline event handler or a javascript: link (the app's FilePreview.kt). */
export const hasScripts = (html: string) => /<script\b|\son[a-z]+\s*=|javascript:/i.test(html)
