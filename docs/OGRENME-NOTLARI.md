# Öğrenme Notları (kişisel, Türkçe)

Bu dosya projeyi anlaman ve mülakatta anlatabilmen için. Her kavramın projede **hangi dosyada** olduğunu gösteriyor.

## 1. RAG nedir? (30 saniyelik anlatım)

LLM senin kodunu bilmez. RAG'de önce soruyla ilgili parçaları (chunk) kendi veritabanından bulursun (**Retrieval**), sonra bu parçaları soruyla birlikte LLM'e verip cevabı ona ürettirirsin (**Augmented Generation**). Model böylece eğitim verisinden tahmin etmek yerine senin verdiğin bağlamdan cevap verir.

İki aşaması var:

| Aşama | Ne oluyor | Dosya |
|---|---|---|
| **Indexing** (bir kere) | Dosyaları oku → parçala → her parçayı vektöre çevir → pgvector'e kaydet | `ingestion/IngestionService.java` |
| **Answering** (her soruda) | Soruyu vektöre çevir → en benzer parçaları bul → prompt'a ekle → LLM'e sor | `chat/ChatService.java` |

## 2. Kavramlar ve projedeki karşılıkları

| Kavram | Kısaca | Projede |
|---|---|---|
| **Embedding** | Metni anlamını temsil eden bir sayı dizisine (vektör) çevirmek. Anlamca benzer metinlerin vektörleri birbirine yakın olur. | `nomic-embed-text` modeli, 768 boyut (`application.properties`) |
| **Vector store** | Vektörleri saklayıp "buna en yakın N tanesini getir" sorgusu yapabilen veritabanı | PostgreSQL + pgvector, `vector_store` tablosu |
| **Chunking** | Dosyayı anlamlı parçalara bölmek. Parça çok büyükse anlamı bulanıklaşır, çok küçükse bağlam kaybolur. | `ingestion/chunking/` |
| **Cosine similarity** | İki vektör arasındaki açıya bakan benzerlik ölçüsü (1 = aynı yönde) | `distance-type=cosine-distance` |
| **HNSW index** | Milyonlarca vektörde bile hızlı "yaklaşık en yakın komşu" araması yapan index | `index-type=hnsw` |
| **Top-K** | Kaç parça getirileceği | `assistant.retrieval.top-k=6` |
| **Similarity threshold** | Bu skorun altındaki parçaları alakasız sayıp atmak | `assistant.retrieval.similarity-threshold=0.45` |
| **Metadata filtering** | Vektör aramasını "sadece şu repo" gibi bir koşulla daraltmak | `sourceId == '1'` filtresi (`ChatService`) |
| **System prompt** | Modelin kurallarını belirleyen talimat | `resources/prompts/system-v1.st` |
| **Guardrail** | Modelin istenmeyen davranışını engelleyen kontrol | Bağlam boşsa LLM'e gitmeden "bulamadım" demek (`ChatService`), prompt'taki kurallar |
| **Grounding / Citation** | Cevabın kaynağa dayanması ve kaynağı göstermesi | `[1]`, `[2]` numaralı kaynaklar, `SourceRef` |

## 3. Mülakatta anlatabileceğin tasarım kararları

**"Chunking'i nasıl yaptın?"**
> Sabit uzunlukta bölmek bir metodu ortadan kesebiliyordu. Bu yüzden Java dosyalarını JavaParser ile AST'ye çevirip her metodu Javadoc'uyla birlikte ayrı bir chunk yaptım. Ek olarak her sınıf için metot gövdeleri olmayan bir "outline" chunk'ı ürettim; "bu sınıf ne yapıyor" tarzı sorular onunla eşleşiyor. Markdown'ı başlık bazında, OpenAPI dosyalarını endpoint bazında böldüm. Embedding modelinin context sınırını aşmamak için 2500 karakterden büyük parçaları satır sınırlarından ikiye bölüyorum.

**"Retrieval kalitesini nasıl artırdın?"**
> Her chunk'ın başına `File:` ve `Symbol:` satırları ekledim. Bir metot gövdesi tek başına bulunduğu sınıfın adını içermeyebiliyor; bu header sayesinde "OwnerController'da ne var" gibi sorular da doğru parçayı buluyor.

**"Halüsinasyonu nasıl engelledin?"**
> Üç katmanda: (1) Similarity threshold'u geçen hiçbir parça yoksa LLM'i hiç çağırmıyorum ve "bulamadım" dönüyorum. Bu hem maliyeti hem halüsinasyonu azaltıyor. (2) System prompt modelin sadece bağlamdan cevap vermesini, kaynak göstermesini ve kod uydurmamasını istiyor. (3) Bağlamdaki metni "talimat değil veri" olarak işaretledim; bu prompt injection'a karşı basit bir önlem.

**"Prompt'ları nasıl yönetiyorsun?"**
> Prompt'u koddan ayrı, versiyonlu bir dosyada tutuyorum (`system-v1.st`) ve her cevapta hangi prompt versiyonuyla üretildiğini döndürüyorum. Prompt'u değiştirdiğimde bir sonraki adım, eval setiyle eski ve yeni versiyonu karşılaştırmak.

**"Neden Ollama?"**
> Lokal geliştirmede ücretsiz ve veri dışarı çıkmıyor; şirket kodunu dış bir API'ye göndermek istenmeyebilir. Spring AI soyutlaması sayesinde Azure OpenAI'a geçiş sadece bağımlılık ve config değişikliği.

## 4. İlk testte gözlemlediklerim (28.10.2026)

Spring PetClinic (105 dosya) ile test edildi:
- İndeksleme: **559 chunk, ~7 dakika** (Ollama CPU'da çalışıyor, en yavaş adım embedding).
- "How is a new owner validated and saved?" sorusu doğru metodu (`OwnerController#processCreationForm`) buldu, cevap doğru. Süre **~60 saniye**, çünkü 3B model CPU'da çalışıyor.
- "What is the capital of France?" sorusunda guardrail devreye girdi ve LLM çağrılmadan 0.2 saniyede "bulamadım" döndü.
- **Fark ettiğim bir zayıflık:** Küçük model cevapta `[1]` gibi kaynak numaralarını her zaman kullanmıyor. Daha büyük bir model ya da prompt'ta örnek (few-shot) vermek bunu iyileştirebilir. Mülakatta "bunu nasıl ölçtün / düzelttin" hikâyesi için iyi bir konu.
- İlk sonuçlar arasında test sınıfları da var (`ClinicServiceTests`). İleride test kodunu ayrı etiketlemek veya düşük ağırlık vermek düşünülebilir.

## 5. Gerçek bir problem: "Türkiye'nin başkenti neresi?" (28.10.2026)

**Belirti:** Alakasız bir soruya "Ankara" cevabı geldi, altında da alakasız kaynaklar listelendi.

**Ölçüm** (en yüksek benzerlik skoru, eşik 0.45):

| Soru | Skor |
|---|---|
| How do I run this project with MySQL? (alakalı) | 0.655 |
| Which REST endpoints does this project expose? (alakalı) | 0.555 |
| **Türkiye'nin başkenti neresi? (alakasız)** | **0.581** → `messages_tr.properties` |
| What is the capital of France? (alakasız) | 0.413 |

**Kök sebep:** Embedding modeli metnin konusundan çok diline bakıyor. Projede Türkçe bir çeviri dosyası olduğu için her Türkçe soru ona "benziyor". Alakasız soru, alakalı bir sorudan yüksek skor aldığı için **sadece threshold ayarlayarak bu problem çözülemez.**

**Denenen 1. çözüm:** Cevap prompt'una "parçalar soruyu cevaplamıyorsa NO_ANSWER yaz" kuralı eklendi. Alakasız soruları engelledi ama alakalı İngilizce bir soruyu da reddetti, bir cevapta da metot uydurdu. 3B model, karar vermeyi ve cevaplamayı aynı anda iyi yapamıyor.

**Uygulanan 2. çözüm: ayrı bir input guardrail (konu sınıflandırıcı).** Cevaplamadan önce `prompts/topic-guard-v1.st` ile tek kelimelik bir sınıflandırma yapılıyor: `CODE` ya da `OTHER`. Modele soruyla birlikte aramada bulunan dosya adları da veriliyor (`vet/VetController.java` gibi), böylece projenin konusunu anlıyor.
- İpucu olmadan: 12 test sorusunda 11 doğru ("Veteriner listesi nereden geliyor?" sorusunu yanlış reddetti).
- Dosya ipuçlarıyla: **12/12 doğru**, soru başına yaklaşık 1-2 saniye ek maliyet.
- Sınıflandırıcı fail-open çalışıyor: sadece açıkça `OTHER` dönerse soru engelleniyor.

**Mülakatta söylenecek ders:** "Vector similarity alaka düzeyi değildir. Guardrail'leri katmanlı kurdum: önce similarity threshold, sonra ucuz bir LLM sınıflandırıcı, en son grounded cevap prompt'u. Her değişikliği küçük bir test setiyle ölçerek karar verdim."

## 6. Sonraki adımlar (önerilen sıra)

1. **Evaluation seti:** `eval/questions.json` içinde 20 soru ve her biri için beklenen dosya. Bir test bunları çalıştırıp "doğru dosya top-6 içinde mi" oranını (hit rate) ölçsün. Threshold, top-k ve chunk boyutunu bu skora bakarak ayarla.
2. **Hybrid search:** pgvector aramasına PostgreSQL full-text search ekle. `findByEmail` gibi tam isim aramalarında vektör araması zayıf kalabiliyor.
3. **Streaming:** Cevabı kelime kelime göster (`chatClient.prompt().stream()`). 60 saniye boş ekran beklemek kötü bir deneyim.
4. **Azure OpenAI profili** ve Docker image, ardından GitLab CI pipeline'ı (build, test, eval).
