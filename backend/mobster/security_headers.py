"""Small WSGI response wrapper for baseline browser security headers."""

_SECURITY_HEADERS = (
    ("X-Content-Type-Options", "nosniff"),
    ("X-Frame-Options", "DENY"),
    ("Referrer-Policy", "no-referrer"),
    ("Permissions-Policy", "camera=(), microphone=(), geolocation=()"),
    ("Cross-Origin-Opener-Policy", "same-origin"),
)


def wrap_start_response(start_response):
    """Return a start_response callback that adds missing security headers."""
    def secured(status, headers, exc_info=None):
        present = {name.lower() for name, _ in headers}
        additions = [(name, value) for name, value in _SECURITY_HEADERS
                     if name.lower() not in present]
        return start_response(status, list(headers) + additions, exc_info)
    return secured
