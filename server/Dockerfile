# Il catalogo comune della Biblioteca in un container (gunicorn). I dati (il database e le impostazioni) stanno in
# data/, montata da docker-compose.yml.
FROM python:3.12-slim

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1

WORKDIR /app

COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt gunicorn==23.0.0

COPY biblioteca_server ./biblioteca_server
COPY wsgi.py .

EXPOSE 8000

# un processo solo: il blocco dopo le password sbagliate è in memoria e SQLite vuole uno scrittore per volta
CMD ["gunicorn", "--bind", "0.0.0.0:8000", "--workers", "1", "--threads", "4", "--timeout", "120", "--access-logfile", "-", "wsgi:app"]
