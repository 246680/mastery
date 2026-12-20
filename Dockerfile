FROM python:3.11-slim
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1
WORKDIR /srv/backend
COPY backend/requirements.txt .
RUN sed '/^pgserver==/d' requirements.txt >/tmp/runtime.txt && pip install --no-cache-dir --retries 2 -r /tmp/runtime.txt
RUN mkdir /private && chown 10001:10001 /private && chmod 700 /private
COPY docs/openapi.yaml /srv/docs/openapi.yaml
COPY backend/*.py ./
COPY backend/migrations/*.sql ./migrations/
USER 10001:10001
CMD ["python","pilot.py","api"]
