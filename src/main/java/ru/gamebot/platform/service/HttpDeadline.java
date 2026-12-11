package ru.gamebot.platform.service;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** HTTP-запрос с жёстким пределом на весь ответ. HttpRequest.timeout на Java 21 действует только до получения заголовков:
 *  если сервер замолчал посреди тела ответа, httpClient.send ждёт бесконечно. */
final class HttpDeadline {

    private static final int DEADLINE_SECONDS = 30;

    private HttpDeadline() {
    }

    static <T> HttpResponse<T> send(HttpClient client, HttpRequest request, HttpResponse.BodyHandler<T> handler)
            throws IOException, InterruptedException {
        CompletableFuture<HttpResponse<T>> future = client.sendAsync(request, handler);
        try {
            return future.get(DEADLINE_SECONDS, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            throw new IOException("No full response within " + DEADLINE_SECONDS + " s", e);
        } catch (InterruptedException e) {
            future.cancel(true);
            throw e;
        } catch (ExecutionException e) {
            throw new IOException(e.getCause() == null ? e.getMessage() : e.getCause().toString(), e);
        }
    }
}
