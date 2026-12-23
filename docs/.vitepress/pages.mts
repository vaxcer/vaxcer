import { writeFile } from 'node:fs/promises'
import { join } from 'node:path'
import type { HeadConfig, UserConfig } from 'vitepress'
import { resolveExportedMarkdownLinks } from './markdown-links.mts'

export const docsOrigin = 'https://vaxcer.org'

function pageUrl(page: string) {
  const path = page.replace(/(^|\/)index\.md$/, '$1').replace(/\.md$/, '')
  return new URL(path, docsOrigin).href
}

export function pageConfig(development = false): UserConfig {
  return {
    sitemap: development ? undefined : { hostname: docsOrigin },
    transformHead({ page }) {
      if (development || page === '404.md') {
        return [['meta', { name: 'robots', content: 'noindex' }]]
      }
    },
    transformPageData(page, { siteConfig }) {
      const file = page.relativePath
      if (development || file === '404.md') return

      const english = file.startsWith('en/')
      const source = file.replace(/^en\//, '')
      const url = pageUrl(file)
      if (source === 'index.md') {
        page.title = english ? 'Kotlin web framework documentation' : 'Kotlin 웹 프레임워크 문서'
      } else if (!english && !/[가-힣]/.test(page.title)) {
        page.title += source.startsWith('reference/') ? ' 레퍼런스' : ' 가이드'
      }

      const head: HeadConfig[] = page.frontmatter.head ??= []
      head.push(
        ['link', { rel: 'canonical', href: url }],
        ['meta', { property: 'og:type', content: 'website' }],
        ['meta', { property: 'og:site_name', content: 'vaxcer' }],
        ['meta', { property: 'og:title', content: page.title }],
        ['meta', { property: 'og:description', content: page.description }],
        ['meta', { property: 'og:url', content: url }],
        ['meta', { property: 'og:image', content: docsOrigin + '/brand/vaxcer-preview.png' }],
        ['meta', { property: 'og:image:alt', content: 'vaxcer' }],
        ['meta', { name: 'twitter:card', content: 'summary_large_image' }],
      )
      if (siteConfig.pages.includes(english ? source : 'en/' + source)) {
        head.push(
          ['link', { rel: 'alternate', hreflang: 'ko-KR', href: pageUrl(source) }],
          ['link', { rel: 'alternate', hreflang: 'en', href: pageUrl('en/' + source) }],
        )
      }
      if (file === 'index.md') {
        head.push(['script', { type: 'application/ld+json' }, JSON.stringify({
          '@context': 'https://schema.org', '@type': 'WebSite', name: 'vaxcer', url,
        })])
      }
    },
    async buildEnd(config) {
      await resolveExportedMarkdownLinks(config, docsOrigin)
      if (!development) {
        await writeFile(join(config.outDir, 'robots.txt'), `User-agent: *\nAllow: /\n\nSitemap: ${docsOrigin}/sitemap.xml\n`)
      }
    },
  }
}
