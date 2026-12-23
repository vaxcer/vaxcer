package org.vaxcer.web.http

/** Common media types for `@Produces` and the `Content-Type` header. Use a string for any other type. */
public object MediaType {
    public const val APPLICATION_JSON: String = "application/json"
    public const val APPLICATION_NDJSON: String = "application/x-ndjson"
    public const val APPLICATION_XML: String = "application/xml"
    public const val APPLICATION_YAML: String = "application/yaml"
    public const val APPLICATION_CBOR: String = "application/cbor"
    public const val APPLICATION_PDF: String = "application/pdf"
    public const val APPLICATION_ZIP: String = "application/zip"
    public const val APPLICATION_OCTET_STREAM: String = "application/octet-stream"
    public const val TEXT_PLAIN: String = "text/plain"
    public const val TEXT_HTML: String = "text/html"
    public const val TEXT_CSS: String = "text/css"
    public const val TEXT_JAVASCRIPT: String = "text/javascript"
    public const val TEXT_CSV: String = "text/csv"
    public const val TEXT_XML: String = "text/xml"
    public const val TEXT_MARKDOWN: String = "text/markdown"
    public const val TEXT_EVENT_STREAM: String = "text/event-stream"
    public const val IMAGE_SVG: String = "image/svg+xml"
    public const val IMAGE_PNG: String = "image/png"
    public const val IMAGE_JPEG: String = "image/jpeg"
    public const val IMAGE_GIF: String = "image/gif"
    public const val IMAGE_WEBP: String = "image/webp"
}
