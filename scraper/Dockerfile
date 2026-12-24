# Step 1: install the libraries and our code. Nothing of this step is in the final image
# except the finished folder.
FROM python:3.13-slim AS build
RUN pip install --no-cache-dir uv==0.11.32
# Compile the Python files now, so that the container starts faster.
ENV UV_COMPILE_BYTECODE=1 UV_LINK_MODE=copy UV_PYTHON_DOWNLOADS=never
WORKDIR /app
# The libraries change less often than our code, so Docker can use this layer again.
COPY pyproject.toml uv.lock ./
RUN uv sync --locked --no-dev --no-install-project
COPY README.md ./
COPY src ./src
RUN uv sync --locked --no-dev --no-editable

# Step 2: the final image.
FROM python:3.13-slim
COPY --from=build /app/.venv /app/.venv
ENV PATH="/app/.venv/bin:$PATH" PYTHONDONTWRITEBYTECODE=1 SPORTS_NEWS_CLUBS=/config/clubs.toml
WORKDIR /app
# The scraper needs no rights on the system.
USER 10001
ENTRYPOINT ["sports-news"]
CMD ["--help"]
