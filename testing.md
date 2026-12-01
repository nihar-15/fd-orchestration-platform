
nohup ./gradlew :fd-orchestrator-service:bootRun > orchestrator.log 2>&1 &
tail -f orchestrator.log




lsof -nP -iTCP:8080 -sTCP:LISTEN  # check who is runing on the port 


## Creating FD 
 
curl --request POST \
  --url 'https://zany-waddle-ggwqqwpxw67fw6qx-8080.app.github.dev/v1/deposits' \
  --header 'Content-Type: application/json' \
  --header 'Accept: application/json' \
  --header 'X-Client-Id: mobile-banking-app' \
  --header 'Idempotency-Key: fd-booking-2026-12-001' \
  --data '{
    "customerRef": "CUST-2026-008421",
    "sourceAccount": "501234567890",
    "amount": 250000,
    "tenureMonths": 12
  }'

  ![alt text](image.png)

  Hitting the same again 
  ![alt text](image-1.png)

  Transaction ref : FDfaf5e7f3a2bd3e158d


![alt text](image-3.png)
 
 
  https://zany-waddle-ggwqqwpxw67fw6qx-8080.app.github.dev/v1/depositsv1/deposits/FD6e37f91a3eb73bd192

  ![alt text](image-2.png)

