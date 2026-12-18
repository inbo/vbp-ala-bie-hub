package au.org.ala.bie

import org.jsoup.Jsoup
import spock.lang.Specification
import spock.lang.Unroll

class PluginReportServiceSpec extends Specification {
    private static final String REPORT = 'https://www.vlaanderen.be/inbo/rapporten/example/results.html'

    def "extracts only the requested section with its chart dependencies"() {
        given:
        def report = Jsoup.parse('''<html><head>
            <link rel="stylesheet" href="site_libs/report.css">
            <link rel="stylesheet" href="site_libs/flanders_generic.css">
            <script src="site_libs/htmlwidgets-1/htmlwidgets.js"></script>
            <script src="site_libs/plotly-binding-1/plotly.js"></script>
            <script src="site_libs/typedarray-1/typedarray.js"></script>
            <script src="site_libs/jquery-1/jquery.js"></script>
            <script src="site_libs/crosstalk-1/crosstalk.js"></script>
            <script src="site_libs/plotly-main-1/plotly.js"></script>
            <script src="unrelated.js"></script>
            </head><body><main id="quarto-document-content">
            <section id="sec-first"><img src="first.png"><script type="application/json">{}</script></section>
            <section id="sec-second">Other species</section>
            </main></body></html>''', REPORT)

        when:
        def result = Jsoup.parse(PluginReportService.sectionHtml(report, REPORT, 'sec-first'))

        then:
        result.select('section#sec-first img[src=first.png]').size() == 1
        result.select('section#sec-first script[type=application/json]').size() == 1
        result.select('section#sec-second').isEmpty()
        result.select('head script[src]').size() == 6
        result.select('head script[src=unrelated.js]').isEmpty()
        result.select('head link[href*=flanders_generic.css]').isEmpty()
        result.selectFirst('base').attr('href') == REPORT
    }

    @Unroll
    def "rejects an invalid or unapproved report URL: #url"() {
        when:
        PluginReportService.validateUrl(REPORT, url)

        then:
        thrown(IllegalArgumentException)

        where:
        url << [
                null,
                REPORT,
                REPORT + '#other',
                REPORT + '#sec-first%20other',
                REPORT + '?other=1#sec-first',
                'https://www.vlaanderen.be.evil.example/inbo/rapporten/example/results.html#sec-first'
        ]
    }

    def "accepts a configured section and rejects a missing section"() {
        expect:
        PluginReportService.validateUrl(REPORT, REPORT + '#sec-first') == 'sec-first'

        when:
        PluginReportService.sectionHtml(Jsoup.parse('<main id="quarto-document-content"></main>'), REPORT, 'sec-first')

        then:
        thrown(NoSuchElementException)
    }
}
