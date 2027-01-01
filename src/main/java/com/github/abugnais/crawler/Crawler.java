package com.github.abugnais.crawler;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

public class Crawler {

    public SiteMap crawl(URL baseUrl) {
        final var pages  = new HashSet<Page>();
        final var visitedUrls = new HashSet<String>();
        final var urlQueue = new LinkedList<String>();
        final var brokenUrls = new HashSet<String>();
        final var malformedUrls = new HashSet<String>();
        final var externalUrls = new HashSet<String>();
        final var robotsCache = new HashMap<String, Set<String>>();

        urlQueue.add(baseUrl.toString());

        while (!urlQueue.isEmpty()) {
            final var currentUrl = urlQueue.poll();

            if (visitedUrls.contains(currentUrl)) {
                continue;
            }

            visitedUrls.add(currentUrl);

            try {
                final var currentPageUrl = new URL(currentUrl);

                // Skip non-HTTP(S) schemes (mailto:, javascript:, tel:, ftp:, etc.)
                final var protocol = currentPageUrl.getProtocol();
                if (!"http".equalsIgnoreCase(protocol) && !"https".equalsIgnoreCase(protocol)) {
                    continue;
                }

                // Respect robots.txt: skip disallowed paths
                if (isDisallowedByRobotsTxt(currentPageUrl, robotsCache)) {
                    continue;
                }

                final var page = parse(currentPageUrl, baseUrl);

                pages.add(page);
                urlQueue.addAll(page.children);
            } catch (DifferentDomainException exception) {
                  externalUrls.add(currentUrl);
            } catch (MalformedURLException e) {
                malformedUrls.add(currentUrl);
            } catch (Exception e) {
                brokenUrls.add(currentUrl);
            }
        }
        return new SiteMap(baseUrl.toString(), pages, brokenUrls, malformedUrls, externalUrls);
    }

    private boolean isDisallowedByRobotsTxt(URL url, Map<String, Set<String>> cache) {
        final var host = url.getHost();
        if (host == null) {
            return false;
        }
        final var disallowed = cache.computeIfAbsent(host, this::fetchRobotsTxtDisallowed);
        final var path = url.getPath();
        return disallowed.stream().anyMatch(path::startsWith);
    }

    private Set<String> fetchRobotsTxtDisallowed(String host) {
        final var disallowed = new HashSet<String>();
        try {
            final var robotsUrl = new URL("http", host, 80, "/robots.txt");
            final var connection = (HttpURLConnection) robotsUrl.openConnection();
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(5000);
            try (final var reader = new BufferedReader(new InputStreamReader(connection.getInputStream()))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    final var trimmed = line.trim();
                    if (trimmed.toLowerCase().startsWith("disallow:")) {
                        final var value = trimmed.substring("disallow:".length()).trim();
                        if (!value.isEmpty()) {
                            disallowed.add(value);
                        }
                    }
                }
            }
        } catch (Exception e) {
            // If robots.txt is unavailable, default to allowing all.
        }
        return disallowed;
    }

    private Page parse(URL url, URL baseUrl) throws IOException {

        if (isDifferentDomain(url, baseUrl)) {
            throw new DifferentDomainException(url.toString());
        }

        final var document = Jsoup.connect(url.toString()).timeout(10000).get();
        final var scripts = getScripts(document);
        final var styles = getStyles(document);
        final var urls = getUrls(document);

        return new Page(url.toString(), styles, scripts, urls);
    }

    private boolean isDifferentDomain(URL currentURL, URL baseURL) {
        final var currentHost = currentURL.getHost();
        final var baseHost = baseURL.getHost();
        if (currentHost == null || baseHost == null) {
            return true;
        }
        final var baseUrlHost = removeWWW(baseHost);
        final var urlHost = removeWWW(currentHost);

        return !Objects.equals(urlHost, baseUrlHost);
    }

    private Set<String> getScripts(Document document) {
        return document.select("script[src]").stream()
                .map(it -> it.absUrl("src"))
                .collect(Collectors.toSet());
    }

    private Set<String> getStyles(Document document) {
        return document.select("link[rel=stylesheet][href]").stream()
                .map(it -> it.absUrl("href"))
                .collect(Collectors.toSet());
    }

    private Set<String> getUrls(Document document) {
        return document.select("a[href]").stream()
                .map(it -> it.absUrl("href"))
                .map(this::normalizeUrl)
                .collect(Collectors.toSet());
    }

    private String normalizeUrl(String url) {
        try {
            final var parsed = new URL(url);
            return new URL(
                    parsed.getProtocol(),
                    parsed.getHost(),
                    parsed.getPort() == -1 ? (parsed.getProtocol().equals("https") ? 443 : 80) : parsed.getPort(),
                    parsed.getPath().isEmpty() ? "/" : parsed.getPath()
            ).toString();
        } catch (MalformedURLException e) {
            return url;
        }
    }

    private String removeWWW(String host) {
        return host.replaceFirst("^www\\.", "");
    }
}
