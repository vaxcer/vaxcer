import { defineConfig, type DefaultTheme } from 'vitepress'
import llmstxt from 'vitepress-plugin-llms'
import { resolveExportedMarkdownLinks } from './markdown-links.mts'

function sidebar(locale: 'ko' | 'en'): DefaultTheme.SidebarItem[] {
  const label = (ko: string, en: string) => locale === 'ko' ? ko : en
  const page = (path: string, ko: string, en: string) => ({
    text: label(ko, en),
    link: (locale === 'ko' ? '' : '/en') + path,
  })
  const database = (slug: string, name: string) => {
    const path = '/guide/data/' + slug
    return {
      ...page(path + '/', name, name),
      collapsed: true,
      items: [
        page(path + '/vaxcer', 'vaxcer', 'vaxcer'),
        page(path + '/exposed', 'Exposed', 'Exposed'),
        page(path + '/komapper', 'Komapper', 'Komapper'),
      ],
    }
  }

  return [
    {
      text: label('시작', 'Getting started'),
      items: [
        page('/guide/getting-started', '시작하기', 'Getting started'),
        page('/guide/project-cli', '프로젝트 생성 CLI', 'Project generator'),
        page('/guide/execution-model', '실행 모델', 'Execution model'),
      ],
    },
    {
      text: label('웹', 'Web'),
      items: [
        {
          ...page('/guide/controllers', '컨트롤러', 'Controllers'),
          items: [
            page('/guide/json', 'JSON 요청과 응답', 'JSON requests and responses'),
            page('/guide/formats', '요청과 응답 형식', 'Request and response formats'),
            page('/guide/templates', 'HTML 템플릿', 'HTML templates'),
            page('/guide/forms-and-uploads', '폼과 파일 업로드', 'Forms and file uploads'),
          ],
        },
        page('/guide/validation', '요청 검증', 'Request validation'),
        page('/guide/errors', '예외 처리', 'Exception handling'),
        page('/guide/filters', '필터, 인터셉터, CORS', 'Filters, interceptors, and CORS'),
        page('/guide/rate-limiting', '요청 횟수 제한', 'Rate limiting'),
        page('/guide/streaming', '스트리밍', 'Streaming'),
        page('/guide/websocket', 'WebSocket', 'WebSocket'),
        page('/guide/graphql', 'GraphQL API', 'GraphQL APIs'),
        page('/guide/grpc', 'gRPC', 'gRPC'),
        page('/guide/static-files', '정적 파일', 'Static files'),
        page('/guide/http-client', 'HTTP 클라이언트', 'HTTP clients'),
        page('/guide/server', '서버 운영', 'Running the server'),
      ],
    },
    {
      text: label('애플리케이션', 'Application'),
      items: [
        page('/guide/di', '의존성 주입', 'Dependency injection'),
        page('/guide/configuration', '설정', 'Configuration'),
        page('/guide/local-cache', '조회 캐시', 'Caching lookups'),
        page('/guide/application-modes', '애플리케이션 실행 모드', 'Application modes'),
        page('/guide/startup', '시작 로그와 배너', 'Startup logs and banners'),
        page('/guide/shell', '셸과 명령어', 'Shell and commands'),
        page('/guide/devtools', '애플리케이션 진단', 'Application diagnostics'),
        page('/guide/background-jobs', '백그라운드 작업', 'Background jobs'),
        page('/guide/mail', '이메일 보내기', 'Send email'),
        page('/guide/health', '헬스 체크', 'Health checks'),
        page('/guide/metrics', 'Prometheus 메트릭', 'Prometheus metrics'),
        page('/guide/tracing', '분산 추적', 'Distributed tracing'),
        {
          ...page('/guide/openapi', 'OpenAPI 문서', 'OpenAPI documents'),
          items: [
            page('/guide/openapi-customization', '생성 문서 편집', 'Customize the generated document'),
          ],
        },
        page('/guide/security', '인증과 인가', 'Authentication and authorization'),
        {
          ...page('/guide/testing', '테스트', 'Testing'),
          items: [page('/guide/controller-testing', '서버 없이 컨트롤러 테스트', 'Test a controller without a server')],
        },
      ],
    },
    {
      text: label('데이터', 'Data'),
      items: [
        page('/guide/data/', '데이터 모듈', 'Data modules'),
        {
          ...page('/guide/data/rdb/', '관계형 데이터베이스 (RDB)', 'Relational databases (RDB)'),
          collapsed: true,
          items: [
            database('postgresql', 'PostgreSQL'),
            database('mysql-mariadb', 'MySQL / MariaDB'),
            page('/guide/data/h2', 'H2', 'H2'),
            page('/guide/data/sqlserver', 'SQL Server', 'SQL Server'),
            page('/guide/data/oracle', 'Oracle', 'Oracle'),
            page('/guide/data/flyway', 'Flyway 마이그레이션', 'Flyway migrations'),
            page('/guide/data/sql-repositories', 'SQL 저장소', 'SQL repositories'),
            page('/reference/data-access', 'vaxcer-data API', 'vaxcer-data API'),
          ],
        },
        page('/guide/data/mongodb', 'MongoDB', 'MongoDB'),
        page('/guide/redis', 'Redis', 'Redis'),
        {
          ...page('/guide/data/kafka/', 'Kafka', 'Kafka'),
          collapsed: true,
          items: [
            page('/guide/messaging', '메시지 발행과 구독', 'Publish and consume messages'),
            page('/guide/kafka-projection', 'SQL 조회 모델 갱신', 'Update a SQL read model'),
            page('/guide/kafka-outbox', '아웃박스 이벤트 발행', 'Publish outbox events'),
          ],
        },
        page('/guide/rabbitmq', 'RabbitMQ', 'RabbitMQ'),
      ],
    },
    {
      text: label('빌드와 배포', 'Build and deploy'),
      items: [
        page('/guide/ksp', 'KSP 코드 생성', 'KSP code generation'),
        page('/guide/native-image', '네이티브 이미지', 'Native images'),
      ],
    },
    {
      text: label('참고', 'Reference'),
      items: [
        {
          ...page('/reference/changelog', '버전별 변경 사항', 'Changelog'),
          collapsed: true,
          items: [
            ...['1.5.0', '1.4.1', '1.4.0', '1.3.0', '1.2.1', '1.2.0', '1.1.0', '1.0.1', '1.0.0'].map(version =>
              page('/reference/releases/v' + version.replaceAll('.', '-'), version, version)),
          ],
        },
        page('/reference/compatibility', '호환성 정책', 'Compatibility policy'),
        page('/reference/configuration', '설정 레퍼런스', 'Configuration reference'),
        page('/reference/benchmarks', '벤치마크', 'Benchmarks'),
      ],
    },
  ]
}

const docsOrigin = 'https://vaxcer.org'
const development = process.env.VAXCER_DOCS_CHANNEL === 'dev'
const releaseBase = '/'
const developmentBase = releaseBase + 'dev/'
const base = development ? developmentBase : releaseBase
const llmsLink = { text: 'llms.txt', link: docsOrigin + base + 'llms.txt' }

function versionMenu(locale: 'ko' | 'en') {
  const english = locale === 'en'
  const release = english ? 'Stable release' : '정식 릴리스'
  const main = english ? 'Development (main)' : '개발 문서 (main)'
  const otherBase = development ? releaseBase : developmentBase
  return {
    text: development ? main : release,
    items: [{ text: development ? release : main, link: docsOrigin + otherBase + (english ? 'en/' : '') }],
  }
}

const editPattern = 'https://github.com/vaxcer/vaxcer/edit/main/docs/:path'
const koreanSidebar = sidebar('ko')
const englishSidebar = sidebar('en')

function pageLinks(items: DefaultTheme.SidebarItem[]): DefaultTheme.SidebarItem[] {
  return items.flatMap(({ text, link, items: children }) => [
    ...(link ? [{ text, link }] : []),
    ...pageLinks(children ?? []),
  ])
}

export default defineConfig({
  lang: 'ko-KR',
  title: development ? 'vaxcer (main)' : 'vaxcer',
  description: 'Kotlin 코루틴과 Netty로 HTTP 요청을 처리하는 vaxcer 웹 프레임워크의 기술 문서',
  base,
  head: [['link', { rel: 'icon', type: 'image/svg+xml', href: base + 'brand/vaxcer-icon.svg' }]],
  cleanUrls: true,
  lastUpdated: true,
  buildEnd: config => resolveExportedMarkdownLinks(config, docsOrigin),
  vite: {
    plugins: [llmstxt({
      domain: docsOrigin,
      excludeIndexPage: false,
      sidebar: [
        { text: '한국어', items: [{ text: '문서 홈', link: '/' }, ...pageLinks(koreanSidebar)] },
        { text: 'English', items: [{ text: 'Documentation', link: '/en' }, ...pageLinks(englishSidebar)] },
      ],
    })],
  },
  locales: {
    root: {
      label: '한국어',
      lang: 'ko-KR',
      themeConfig: {
        nav: [
          { text: '가이드', link: '/guide/getting-started' },
          { text: '설정 레퍼런스', link: '/reference/configuration' },
          versionMenu('ko'),
          llmsLink,
        ],
        outline: { label: '이 페이지', level: [2, 3] },
        docFooter: { prev: '이전', next: '다음' },
        lastUpdated: { text: '수정' },
        editLink: { pattern: editPattern, text: '이 페이지 수정' },
      },
    },
    en: {
      label: 'English',
      lang: 'en',
      description: 'Documentation for vaxcer, a Kotlin web framework built on Netty and coroutines',
      themeConfig: {
        nav: [
          { text: 'Guide', link: '/en/guide/getting-started' },
          { text: 'Configuration reference', link: '/en/reference/configuration' },
          versionMenu('en'),
          llmsLink,
        ],
        outline: { level: [2, 3] },
        editLink: { pattern: editPattern, text: 'Edit this page' },
      },
    },
  },
  themeConfig: {
    logo: { src: '/brand/vaxcer-logo.svg', alt: 'vaxcer' },
    siteTitle: false,
    sidebar: { '/en/': englishSidebar, '/': koreanSidebar },
    socialLinks: [
      { icon: 'github', link: 'https://github.com/vaxcer/vaxcer' },
      { icon: 'discord', link: 'https://discord.gg/4HzGDUJex4' },
    ],
    search: { provider: 'local' },
  },
})
