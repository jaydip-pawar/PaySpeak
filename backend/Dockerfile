FROM python:3.11-slim
WORKDIR /srv/payspeak
COPY backend/requirements.txt ./backend/requirements.txt
RUN pip install --no-cache-dir -r backend/requirements.txt
COPY backend ./backend
COPY ml/payment_ner ./ml/payment_ner
ENV PYTHONPATH=/srv/payspeak/backend
EXPOSE 8000
CMD ["uvicorn", "app:app", "--host", "0.0.0.0", "--port", "8000"]
