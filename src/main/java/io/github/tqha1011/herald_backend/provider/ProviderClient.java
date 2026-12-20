package io.github.tqha1011.herald_backend.provider;

public interface ProviderClient {

    String name();
    Outcome sendRequest(SendRequest request);
}
