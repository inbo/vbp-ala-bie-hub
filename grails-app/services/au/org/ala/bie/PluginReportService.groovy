package au.org.ala.bie

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

class PluginReportService {
    private static final List<String> WIDGET_DEPENDENCIES = [
            'htmlwidgets-', 'plotly-binding-', 'typedarray-', 'jquery-', 'crosstalk-', 'plotly-main-'
    ]

    String renderSection(String allowedUrl, String requestedUrl) {
        String sectionId = validateUrl(allowedUrl, requestedUrl)
        Document report = Jsoup.connect(allowedUrl)
                .timeout(10000)
                .maxBodySize(3 * 1024 * 1024)
                .followRedirects(false)
                .get()
        return sectionHtml(report, allowedUrl, sectionId)
    }

    static String validateUrl(String allowedUrl, String requestedUrl) {
        try {
            URI allowed = new URI(allowedUrl)
            URI requested = new URI(requestedUrl)
            String fragment = requested.rawFragment
            if (allowed.scheme != 'https' || allowed.host != 'www.vlaanderen.be' ||
                    allowed.userInfo || allowed.port != -1 || allowed.query || allowed.fragment ||
                    !fragment || !(fragment ==~ /sec-[a-z0-9-]+/) ||
                    requested.toString() != allowed.toString() + '#' + fragment) {
                throw new IllegalArgumentException('URL is not an allowed report section')
            }
            return fragment
        } catch (URISyntaxException | NullPointerException e) {
            throw new IllegalArgumentException('Invalid report URL', e)
        }
    }

    static String sectionHtml(Document report, String reportUrl, String sectionId) {
        Element section = report.selectFirst("main#quarto-document-content > section#${sectionId}")
        if (!section) {
            throw new NoSuchElementException(sectionId)
        }

        Document result = Document.createShell(reportUrl)
        result.outputSettings().charset('UTF-8')
        result.head().appendElement('meta').attr('charset', 'UTF-8')
        result.head().appendElement('meta').attr('name', 'viewport').attr('content', 'width=device-width, initial-scale=1')
        result.head().appendElement('base').attr('href', reportUrl).attr('target', '_blank')
        report.head().select('style, link[rel=stylesheet]').findAll {
            !it.attr('href').contains('flanders_generic.css')
        }.each { result.head().appendChild(it.clone()) }

        List<Element> scripts = report.head().select('script[src]').findAll { script ->
            WIDGET_DEPENDENCIES.any { script.attr('src').startsWith('site_libs/' + it) }
        }
        if (WIDGET_DEPENDENCIES.any { dependency ->
            scripts.count { it.attr('src').startsWith('site_libs/' + dependency) } != 1
        }) {
            throw new IOException('Report is missing interactive chart dependencies')
        }
        scripts.each { result.head().appendChild(it.clone()) }

        result.head().appendElement('style').appendText(
                'body { margin: 0; padding: 1rem; } img { max-width: 100%; height: auto; }'
        )
        result.body().appendElement('main').attr('id', 'quarto-document-content').addClass('content')
                .appendChild(section.clone())
        return result.outerHtml()
    }
}
