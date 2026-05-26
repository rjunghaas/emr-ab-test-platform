package main

import(
  "log"
  "fmt"
  "os"
  "strconv"
  "flag"
  "bytes"
  "io"

  "net/http"
  "encoding/json"

  "github.com/jackc/pgx/v5"

  "context"

  grpc "google.golang.org/grpc"
  "google.golang.org/grpc/credentials/insecure"
  pb "baseball_pg/proto"

  "github.com/stripe/stripe-go/v76"
  "github.com/stripe/stripe-go/v76/paymentintent"
)

type Player struct {
  name string
  id int
}

type searchQueryResult struct {
  name string
  num int
}

type ErrorResponseMessage struct {
  Message string `json:"message"`
}

type ErrorResponse struct {
  Error *ErrorResponseMessage `json:"error"`
}

type paymentIntentCreateReq struct {
  Currency string `json: "currency"`
  PaymentMethodType string `json:"PaymentMethodType"`
}

var currPlayer Player
var serverAddr = flag.String("server_addr", "vorp_service:10000", "The server address in the format host:port")

// Allow CORS requests
func enableCors(w *http.ResponseWriter) {
	(*w).Header().Set("Access-Control-Allow-Origin", "*")
}

func setupResponse(w *http.ResponseWriter, req *http.Request) {
  (*w).Header().Set("Access-Control-Allow-Origin", "*")
  (*w).Header().Set("Access-Control-Allow-Methods", "POST, OPTIONS")
  (*w).Header().Set("Access-Control-Allow-Headers", "Accept, Content-Type, Content-Length, Accept-Encoding, X-CSRF-Token, Authorization")
}

func GetPlayerName(name string, c chan Player) {
  var res searchQueryResult
  queryStringHead := "SELECT name, num FROM player where LOWER(name) LIKE "

  // Open database — connection string from DB_URL env var, falls back to local default
  dbURL := os.Getenv("DB_URL")
  if dbURL == "" {
    dbURL = "postgresql://remote:mypass@baseball_db:5432/baseball"
  }
  conn, err := pgx.Connect(context.Background(), dbURL)
  if err != nil {
    fmt.Fprintf(os.Stderr, "Unable to connect to database: %v\n", err)
    os.Exit(1)
  }
  defer conn.Close(context.Background())

  // Construct SQL query with player's name and run query
  queryString := queryStringHead + "LOWER('%" + name + "%');"
  err = conn.QueryRow(context.Background(), queryString).Scan(&res.name, &res.num)

  // Set default player if none found in database
  if err != nil {
    fmt.Fprintf(os.Stderr, "QueryRow failed: %v\n", err)
    res.name = "Yoenis Cespedes"
  }

  // Set currPlayer's name
  currPlayer.name = res.name
  currPlayer.id = res.num
  c <- currPlayer
}

func RespondWithSearchJSON(w http.ResponseWriter, code int, name string, id int){
  // Create JSON object that we will use for response
  type searchRes struct{
    Name string
    Id int
  }

  // Package data in JSON object and write response
  res, _ := json.Marshal(searchRes{name, id})
  enableCors(&w)
  w.Header().Set("Content-Type", "application/json")
  w.Header().Set("charset", "UTF-8")
  w.WriteHeader(code)
  w.Write(res)
}

func RespondWithScrapeJSON(w http.ResponseWriter, code int, vorp float32){
  // Create JSON object that we will use for response
  type scrapeRes struct{
    Vorp float32
  }

  // Package data in JSON object and write response
  res, _ := json.Marshal(scrapeRes{vorp})
  enableCors(&w)
  w.Header().Set("Content-Type", "application/json")
  w.Header().Set("charset", "UTF-8")
  w.WriteHeader(code)
  w.Write(res)
}

func SearchHandler(w http.ResponseWriter, r *http.Request) {
  // Parse user input from URL and search for match in database
  c := make (chan Player)
  nameString := r.URL.Path[8:]
  go GetPlayerName(nameString, c)
  currPlayer = <-c

  RespondWithSearchJSON(w, http.StatusOK, currPlayer.name, currPlayer.id)
}

func CalcVorpHandlerWrapper(w http.ResponseWriter, r *http.Request, client pb.VorpClient) {
  // Parse start and end dates from URL
  startDate := r.URL.Path[8:18]
  endDate := r.URL.Path[19:29]
  id := r.URL.Path[30:]
  i, _ := strconv.ParseInt(id, 10, 32)

  // Create request object for GRPC server
  playerData := &pb.PlayerId {
    Id: int32(i),
    StartDate: startDate,
    EndDate: endDate,
  }

  // Use gRPC stub to call GetVorp
  vorp, _ := client.GetVorp(context.Background(), playerData)

  // Write result to JSON and send back to client
  RespondWithScrapeJSON(w, http.StatusOK, float32(vorp.Vorp))
}

// Check request method.  If OPTIONS, respond with CORS preflight check, else call PaymentIntentHandler
func PIHandler(w http.ResponseWriter, r *http.Request) {
  fmt.Println(r.Method)
  if (r.Method == "OPTIONS") {
    w.Header().Set("Access-Control-Allow-Origin", "*")
    w.Header().Set("Access-Control-Allow-Headers", "Origin, X-Requested-With, Content-Type, Accept")
    w.Header().Set("Access-Control-Allow-Methods", "POST, OPTIONS")
    w.WriteHeader(200)
  } else if (r.Method == "POST") {
    PaymentIntentHandler(w, r)
  } else {
    return
  }
}

// Handler function for Stripe Create Payment Intent
// See:  https://github.com/stripe-samples/accept-a-payment/blob/main/custom-payment-flow/server/go/server.go
func PaymentIntentHandler(w http.ResponseWriter, r *http.Request) {
  fmt.Println("PaymentIntentHandler")
  req := paymentIntentCreateReq{}
  json.NewDecoder(r.Body).Decode(&req)

  params := &stripe.PaymentIntentParams{
    Amount: stripe.Int64(5000),
    Currency: stripe.String("usd"),
    PaymentMethodTypes: stripe.StringSlice([]string{"card"}),
  }

  pi, err := paymentintent.New(params)
  if err != nil {
    fmt.Printf("Other error occurred: %v\n", err.Error())
    writeJSONErrorMessage(w, "Unknown server error", 500)
    return
  }

  writeJSON(w, struct {
    ClientSecret string `json:"clientSecret"`
  }{
    ClientSecret: pi.ClientSecret,
  })
}

func writeJSON(w http.ResponseWriter, v interface{}) {
  var buf bytes.Buffer
  if err := json.NewEncoder(&buf).Encode(v); err != nil {
    http.Error(w, err.Error(), http.StatusInternalServerError)
    log.Printf("json.NewEncoder.Encode: %v", err)
    return
  }
  w.Header().Set("Content-Type", "application/json")
  enableCors(&w)
  if _, err := io.Copy(w, &buf); err != nil {
    log.Printf("io.Copy: %v", err)
    return
  }
}

func writeJSONError(w http.ResponseWriter, v interface{}, code int) {
  w.WriteHeader(code)
  writeJSON(w, v)
  return
}

func writeJSONErrorMessage(w http.ResponseWriter, message string, code int) {
  resp := &ErrorResponse{
    Error: &ErrorResponseMessage{
      Message: message,
    },
  }
  writeJSONError(w, resp, code)
}


func main() {
  // When no TLS is used, must specify an insecure GRPC connection
  opts := []grpc.DialOption{
    grpc.WithTransportCredentials(insecure.NewCredentials()),
  }

  // Stripe key — set via STRIPE_SECRET_KEY environment variable
  stripeKey := os.Getenv("STRIPE_SECRET_KEY")
  if stripeKey == "" {
    log.Fatal("STRIPE_SECRET_KEY environment variable is not set")
  }
  stripe.Key = stripeKey

  // Create GRPC connection
  conn, err := grpc.NewClient(*serverAddr, opts...)
  if err != nil {
    fmt.Println(err)
    log.Fatalf("fail to dial: %v", err)
  }
  defer conn.Close()

  // Create GRPC stub
  client := pb.NewVorpClient(conn)

  // Create routes for /search endpoint and listen
  http.HandleFunc("/search/", SearchHandler)
  // Create closure to send GRPC client to handler function
  http.HandleFunc("/scrape/", func(w http.ResponseWriter, r *http.Request) {
    CalcVorpHandlerWrapper(w, r, client)
  })
  // Create route for Stripe
  http.HandleFunc("/create-payment-intent/", PIHandler)
  log.Fatal(http.ListenAndServe(":3308", nil))
}
