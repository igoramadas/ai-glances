window.umamiBeforeSend = (type, payload) => {
  if (!payload || typeof payload.url !== "string") return payload

  try {
    const url = new URL(payload.url, window.location.origin)
    const hostname = window.location.hostname.replace(/^www\./, "")
    const site = hostname == "ramadas.net" ? "home" : hostname.split(".")[0]
    const prefix = `/${site}`

    if (url.pathname !== prefix && !url.pathname.startsWith(`${prefix}/`)) {
      url.pathname = `${prefix}${url.pathname}`
    }

    const absolute = /^[a-z][a-z\d+.-]*:/i.test(payload.url)
    return {...payload, url: absolute ? url.href : `${url.pathname}${url.search}${url.hash}`}
  } catch {
    return payload
  }
}
