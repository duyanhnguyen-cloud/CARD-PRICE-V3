const CORS_HEADERS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type, X-App-Token",
};

const PROMPT = `Bạn là chuyên gia nhận diện thẻ bóng đá và thẻ sưu tầm (Topps Match Attax, Topps Chrome, Merlin, Panini Prizm, Donruss, Select, Pokemon, Yu-Gi-Oh...).

NHIỆM VỤ:
Nhận diện ĐÚNG 1 THẺ nằm gần trung tâm nhất của bức ảnh bằng toàn bộ đặc điểm hình ảnh (khuôn mặt cầu thủ, áo đấu/logo CLB, thiết kế viền, bố cục, hiệu ứng foil, logo bộ thẻ, tên subset và mã số thẻ).

QUY TẮC BẮT BUỘC:
1. Bỏ qua mọi thẻ bị dính ở mép trái/phải/trên/dưới (ví dụ trang bìa còng nhiều thẻ), ngón tay và nền bàn.
2. KHÔNG nhầm chữ nhà tài trợ trên áo đấu (như "Emirates FLY BETTER", "Spotify", "Standard Chartered", "Etihad") thành tên cầu thủ hoặc tên bộ thẻ.
3. Với Topps Match Attax mùa giải dạng XX/YY, quy ước năm theo SportsCardsPro là NĂM KẾT THÚC:
   - Mùa 2024/25 -> "2025"
   - Mùa 2025/26 -> "2026"
   - Mùa 2023/24 -> "2024"
4. Nhận diện rõ subset Match Attax nếu thấy (Base, Black Edge, Limited Edition, Worldies, Gladiators, Platinum Pull, Infinity, Hall of Fame, Lethal Combo, Red Hot & Cold, Chrome Award Winner, UCL Medal Winner Relic, Cup Champion, Stealth Strike, Vintage Vibes, 100 Club, Man of the Match, Skill Star...).
5. Nếu ảnh không phải thẻ sưu tầm, đặt is_card = false.
6. Nếu không thấy rõ mã số thẻ hoặc màu parallel, để chuỗi rỗng "" — tuyệt đối không bịa số.

Trả về DUY NHẤT JSON đúng cấu trúc sau:
{
  "is_card": true,
  "player": "Tên cầu thủ đầy đủ chữ Latin không dấu (vd: Virgil van Dijk hoặc Kylian Mbappe)",
  "year": "4 chữ số năm theo quy ước trên, hoặc rỗng nếu không chắc",
  "brand": "Hãng (Topps, Panini, ...)",
  "set_name": "Tên bộ thẻ ngắn gọn (vd: Match Attax UEFA, Prizm World Cup, Donruss FIFA)",
  "subset": "Tên subset (vd: Base, Black Edge, Skill Star, Worldies...)",
  "parallel": "Màu/biến thể parallel nếu thấy rõ (vd: Aqua, Gold, Green, Silver) hoặc rỗng",
  "card_number": "Mã số thẻ kèm dấu # (vd: #343, #BE1, #98) hoặc rỗng nếu mờ",
  "search_query": "Chuỗi tìm kiếm đầy đủ chữ thường để khớp dữ liệu (vd: 2025 topps match attax uefa black edge virgil van dijk #be1 hoặc 2025 topps match attax uefa virgil van dijk #343; bỏ chữ base)",
  "short_query": "Chuỗi tìm kiếm ngắn gọn chữ thường không có mã số và không có parallel (vd: 2025 topps match attax uefa virgil van dijk)",
  "confidence": "high | medium | low",
  "note": "Giải thích ngắn bằng tiếng Việt dựa trên dấu hiệu hình ảnh (tối đa 1 câu)"
}`;

function jsonResp(payload, status = 200) {
  return new Response(JSON.stringify(payload), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      ...CORS_HEADERS,
    },
  });
}

function cleanJsonText(raw) {
  let t = (raw || "").trim();
  t = t.replace(/^```json\s*/i, "").replace(/^```\s*/i, "").replace(/\s*```$/, "").trim();
  return t;
}


function classifyNumberRarity(text = "", cardType = "") {
  const s = String(text || "").toLowerCase();
  const ct = String(cardType || "").toLowerCase();
  const m = s.match(/(?:\b1\/1\b|\/\s*(?:1|5|10|15|20|25|35|49|50|75|99|100|149|199|299)\b)/i);
  if (m) return { tier: "exact", label: m[0].replace(/\s+/g, ""), isNumbered: true };
  const pr = /\[(?:[^\]]*(?:gold|black|orange|choice|sapphire|dragon|geometric|lava)[^\]]*)\]/i.test(s);
  if ((/\[[^\]]+\]/.test(s) || ct === "parallel") && pr) return { tier: "proxy", label: "Parallel nghi đánh số", isNumbered: false };
  return { tier: "none", label: "", isNumbered: false };
}
export default {
  async fetch(request, env) {
    if (request.method === "OPTIONS") {
      return new Response(null, { status: 204, headers: CORS_HEADERS });
    }

    if (request.method === "GET") {
      return jsonResp({ ok: true, service: "card-vision-worker" });
    }

    if (request.method !== "POST") {
      return jsonResp({ ok: false, error: "Chỉ hỗ trợ POST" }, 405);
    }

    if (env.APP_TOKEN) {
      const token = request.headers.get("X-App-Token") || "";
      if (token !== env.APP_TOKEN) {
        return jsonResp({ ok: false, error: "Sai X-App-Token" }, 401);
      }
    }

    if (!env.GEMINI_API_KEY) {
      return jsonResp({ ok: false, error: "Chưa cấu hình Secret GEMINI_API_KEY trên Worker" }, 500);
    }

    const model = (env.GEMINI_MODEL || "").trim();
    if (!model) {
      return jsonResp({
        ok: false,
        error: "Chưa cấu hình biến GEMINI_MODEL trên Worker (điền mã model Flash hỗ trợ ảnh từ Google AI Studio)",
      }, 500);
    }

    let body;
    try {
      body = await request.json();
    } catch {
      return jsonResp({ ok: false, error: "Body JSON không hợp lệ" }, 400);
    }

    const imageBase64 = typeof body.image_base64 === "string" ? body.image_base64.trim() : "";
    if (!imageBase64) {
      return jsonResp({ ok: false, error: "Thiếu image_base64" }, 400);
    }
    if (imageBase64.length > 6_000_000) {
      return jsonResp({ ok: false, error: "Ảnh quá lớn (tối đa ~4MB)" }, 413);
    }

    const allowedMimes = new Set(["image/jpeg", "image/png", "image/webp"]);
    const mimeType = allowedMimes.has(body.mime_type) ? body.mime_type : "image/jpeg";

    const endpoint = `https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(model)}:generateContent`;
    const geminiReq = {
      contents: [
        {
          role: "user",
          parts: [
            { text: PROMPT },
            { inline_data: { mime_type: mimeType, data: imageBase64 } },
          ],
        },
      ],
      generationConfig: {
        temperature: 0.1,
        responseMimeType: "application/json",
      },
    };

    let apiRes;
    try {
      apiRes = await fetch(endpoint, {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "x-goog-api-key": env.GEMINI_API_KEY,
        },
        body: JSON.stringify(geminiReq),
      });
    } catch (err) {
      return jsonResp({ ok: false, error: `Lỗi kết nối Vision API: ${err?.message || err}` }, 502);
    }

    const rawText = await apiRes.text();
    let apiData = null;
    try {
      apiData = JSON.parse(rawText);
    } catch {
      return jsonResp({ ok: false, error: `Phản hồi không phải JSON (HTTP ${apiRes.status})` }, 502);
    }

    if (!apiRes.ok) {
      const msg = apiData?.error?.message || `HTTP ${apiRes.status}`;
      return jsonResp({ ok: false, error: `Vision API báo lỗi: ${msg}` }, apiRes.status);
    }

    const parts = apiData?.candidates?.[0]?.content?.parts || [];
    const modelText = parts
      .filter((p) => !p.thought && typeof p.text === "string")
      .map((p) => p.text)
      .join("");

    if (!modelText) {
      return jsonResp({ ok: false, error: "AI không trả về nội dung nhận diện." }, 502);
    }

    let parsed;
    try {
      parsed = JSON.parse(cleanJsonText(modelText));
    } catch {
      return jsonResp({ ok: false, error: "AI trả về JSON sai định dạng.", raw: modelText.slice(0, 300) }, 502);
    }

    const card = {
      is_card: Boolean(parsed.is_card),
      player: String(parsed.player || "").trim(),
      year: String(parsed.year || "").trim(),
      brand: String(parsed.brand || "").trim(),
      set_name: String(parsed.set_name || "").trim(),
      subset: String(parsed.subset || "").trim(),
      parallel: String(parsed.parallel || "").trim(),
      card_number: String(parsed.card_number || "").trim(),
      search_query: String(parsed.search_query || "").trim().toLowerCase(),
      short_query: String(parsed.short_query || "").trim().toLowerCase(),
      confidence: ["high", "medium", "low"].includes(parsed.confidence) ? parsed.confidence : "low",
      note: String(parsed.note || "").trim(),
    };
    const rarity = classifyNumberRarity(`${card.search_query} ${card.parallel} ${card.card_number}`, parsed.card_type || "");
    card.rarity_tier = rarity.tier;
    card.rarity_label = rarity.label;
    card.is_numbered = rarity.isNumbered;

    return jsonResp({ ok: true, model, card });
  },
};