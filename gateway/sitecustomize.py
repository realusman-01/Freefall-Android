"""Python startup hook for the isolated Freefall brain subprocess."""
try:
    from gemini_failover import install_gemini_failover

    install_gemini_failover()
except Exception as exc:  # startup must remain available if an optional patch fails
    print(
        "Freefall Gemini failover could not be installed: "
        f"{type(exc).__name__}: {str(exc)[:180]}",
        flush=True,
    )
