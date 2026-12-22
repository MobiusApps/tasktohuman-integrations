using System.Net;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Http.Resilience;
using Polly;
using Polly.CircuitBreaker;

namespace TaskToHuman.Tests;

/// <summary>The README's samples for dependency injection and circuit breakers, compiled and run. Keep the two alike.</summary>
public class DependencyInjectionTests
{
    private sealed class MyHandler : DelegatingHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            request.Headers.Add("X-Mine", "1");
            return base.SendAsync(request, cancellationToken);
        }
    }

    [Fact]
    public async Task Typed_client_with_a_handler_of_the_caller()
    {
        var api = new FakeApi(Repo.Fixture("me").Answer);
        var services = new ServiceCollection();
        services.AddTransient<MyHandler>();
        services.AddSingleton(new TaskToHumanOptions { ApiKey = FakeApi.ApiKey });
        services.AddHttpClient<ITaskToHumanClient, TaskToHumanClient>()
            .AddHttpMessageHandler<MyHandler>()
            .ConfigurePrimaryHttpMessageHandler(() => api);

        await using var provider = services.BuildServiceProvider();
        using var scope = provider.CreateScope();
        var me = await scope.ServiceProvider.GetRequiredService<ITaskToHumanClient>().GetMeAsync();
        SameJson.Assert(Repo.Fixture("me").Body, me);
        Assert.Equal("1", Assert.Single(api.Requests).Header("X-Mine"));
    }

    [Fact]
    public async Task Circuit_breaker_around_the_SDKs_own_retries()
    {
        var api = new FakeApi(FakeApi.Problem(503, "server_error"));
        var services = new ServiceCollection();
        services.AddSingleton(new TaskToHumanOptions { ApiKey = FakeApi.ApiKey, TimeProvider = api.Time });
        services.AddHttpClient<ITaskToHumanClient, TaskToHumanClient>()
            .ConfigurePrimaryHttpMessageHandler(() => api)
            .AddResilienceHandler("tasktohuman", pipeline => pipeline.AddCircuitBreaker(new HttpCircuitBreakerStrategyOptions
            {
                MinimumThroughput = 3,
                FailureRatio = 0.5,
                SamplingDuration = TimeSpan.FromSeconds(30),
                BreakDuration = TimeSpan.FromSeconds(15),
            }));

        await using var provider = services.BuildServiceProvider();
        var client = provider.GetRequiredService<ITaskToHumanClient>();
        await Assert.ThrowsAsync<ServerException>(() => client.GetMeAsync());
        var error = await Assert.ThrowsAsync<ApiConnectionException>(() => client.CreateTaskAsync(new() { TaskType = "t" }, "key-1"));
        Assert.IsAssignableFrom<BrokenCircuitException>(error.InnerException);
        Assert.Equal("key-1", error.IdempotencyKey);
        Assert.Equal(3, api.Requests.Count);
    }

    [Fact]
    public async Task The_callers_standard_resilience_pipeline_instead_of_the_SDKs()
    {
        var api = new FakeApi(FakeApi.Problem(503, "server_error"), Repo.Fixture("create").Answer, FakeApi.Problem(503, "server_error"));
        var services = new ServiceCollection();
        services.AddSingleton(new TaskToHumanOptions { ApiKey = FakeApi.ApiKey, MaxRetries = 0, Timeout = Timeout.InfiniteTimeSpan });
        services.AddHttpClient<ITaskToHumanClient, TaskToHumanClient>()
            .ConfigurePrimaryHttpMessageHandler(() => api)
            .AddStandardResilienceHandler(options =>
            {
                options.Retry.Delay = TimeSpan.FromMilliseconds(1);
                options.Retry.ShouldHandle = args => ValueTask.FromResult(
                    args.Outcome.Result?.StatusCode == HttpStatusCode.TooManyRequests ||
                    (HttpClientResiliencePredicates.IsTransient(args.Outcome) &&
                        args.Context.GetRequestMessage()?.RequestUri?.AbsolutePath.EndsWith("/cancel", StringComparison.Ordinal) != true));
            });

        await using var provider = services.BuildServiceProvider();
        var client = provider.GetRequiredService<ITaskToHumanClient>();
        await client.CreateTaskAsync(new() { TaskType = "t" });
        Assert.Equal(2, api.Requests.Count);
        Assert.Equal(api.Requests[0].Header("Idempotency-Key"), api.Requests[1].Header("Idempotency-Key"));
        Assert.Equal(api.Requests[0].Text, api.Requests[1].Text);

        await Assert.ThrowsAsync<ServerException>(() => client.CancelTaskAsync("01a1e3a7-6489-7106-aa3a-c976287f9999"));
        Assert.Equal(3, api.Requests.Count);
    }
}
