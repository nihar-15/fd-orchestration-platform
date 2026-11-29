# fd-orchestration-platform
fd-orchestration-platform

gradle wrapper --gradle-version 8.14.3

export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
export PATH=$JAVA_HOME/bin:$PATH


export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
export PATH=$JAVA_HOME/bin:$PATH

./gradlew :fd-bank-simulator:clean :fd-bank-simulator:build



curl -X POST "https://super-duper-bassoon-x5qvrr5jq6crr4-8081.app.github.dev/fake-bank/fd" \
  -H "Content-Type: application/json" \
  -H "Accept: application/json" \
  -d '{
    "transactionRef": "FD1001",
    "customerRef": "CUST-1001",
    "sourceAccount": "501234567890",
    "amount": 25000,
    "tenureMonths": 12
  }'


  curl -X GET "https://super-duper-bassoon-x5qvrr5jq6crr4-8081.app.github.dev/fake-bank/transactions/FD1001" \
  -H "Accept: application/json"