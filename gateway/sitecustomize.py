"""Python startup hook for the isolated Freefall brain subprocess."""
try:
    from gemini_failover import install_gemini_failover

    installed = install_gemini_failover()
    print(
        "Freefall Gemini failover hook "
        + ("active" if installed else "provider hook unavailable"),
        flush=True,
    )
except Exception as exc:  # startup must remain available if an optional patch fails
    print(
        "Freefall Gemini failover could not be installed: "
        f"{type(exc).__name__}: {str(exc)[:180]}",
        flush=True,
    )
