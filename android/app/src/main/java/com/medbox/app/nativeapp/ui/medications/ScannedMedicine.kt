package com.medbox.app.nativeapp.ui.medications

import java.text.Normalizer

/** Packaging only. A strength, a package count and an individual dose are different things. */
internal data class ScannedMedicine(
    val name: String,
    val dosageText: String,
    val approvalNumber: String,
    val packageQuantity: Int?,
    val unit: String,
    val boxes: Int?,
    val source: String
)

internal object MedicineLabelParser {
    private val heading = Regex("""^(?:(?:药品)?通用名(?:称)?|药品名称|药名|品名)[:：]?""")
    private val ordinal = Regex("""^\d{1,3}(?:[.、) ]+)(?=[\p{IsHan}])""")
    private val drug = Regex("""[\p{IsHan}][\p{IsHan}A-Za-z0-9()/-]{1,47}?(?<!\d)(?:胶囊|颗粒剂?|注射液|混悬液|口服液|溶液|口服乳|滴眼液|滴鼻液|喷雾剂|凝胶|乳膏|软膏|贴剂|粉剂|散剂|糖浆|丸|片|栓|散|酊|膏|针|剂)(?=$|[\d(,，:【\[×*]|规格|国药|每|用法|一日|每日|口服|数量|有效期)""")
    private val approval = Regex("""国药准字[:：]?([A-Z]{1,2}\d{8})(?!\d)""", RegexOption.IGNORE_CASE)
    private val strength = Regex("""(?<![\d.])\d{1,5}(?:\.\d+)?(?:mg|mcg|μg|µg|ml|g|克|毫克|微克|毫升|%|单位)(?:/[\d.]*[片粒支袋瓶]|/[\d.]*ml)?""", RegexOption.IGNORE_CASE)
    private val pack = Regex("""(?<![\d.])(\d{1,4})(片|粒|支|袋|瓶|丸|贴|枚)(?:(?:/板)?[×*xX](\d{1,3})板)?""")
    private val boxes = Regex("""(?<![\d.])(\d{1,3})盒""")
    private val instructions = Regex("""(?:服用|用法|用量|剂量|一次|一日|每天|每日|每次|早晚|早上|睡前|饭后|饭前|遵医嘱|成人|儿童|注意事项|禁忌|成份|成分|适应症)""")
    private val unrelated = Regex("""(?:医院|药房|门诊|药师|医生|患者|姓名|电话|地址|支付|费用|收款|处方笺|说明书|有限公司|生产企业|合计|有效期|批号|生产日期|单价)""")

    fun parse(raw: String): List<ScannedMedicine> {
        val entries = mutableListOf<Pair<String, MutableList<String>>>()
        for (line in Normalizer.normalize(raw.take(12000), Normalizer.Form.NFKC).split('\n', ';', '；')) {
            val clean = line.trim().replace(ordinal, "").replace(Regex("""\s+"""), "")
                .replace("緩", "缓").replace("釋", "释").replace("膠囊", "胶囊")
                .replace("顆粒", "颗粒").replace("規格", "规格").replace("國藥準字", "国药准字")
                .replace("【通用名称】", "通用名称:").replace("【药品名称】", "药品名称:")
            if (clean.isEmpty()) continue
            val labeled = heading.containsMatchIn(clean)
            val text = clean.replace(heading, "").trimStart('、', ':', '·')
            val packaging = text.split(instructions, limit = 2).first()
            val candidate = drug.find(packaging)?.value
                ?: if (labeled) packaging.substringBefore("规格").substringBefore("国药").trimEnd(',', ':') else ""
            if (candidate.isNotBlank() && !unrelated.containsMatchIn(candidate)) {
                entries.add(candidate to mutableListOf(packaging))
            } else if (entries.isNotEmpty() && !unrelated.containsMatchIn(text) &&
                (text.startsWith("规格") || text.startsWith("包装") || text.startsWith("国药准字") ||
                    strength.matches(text) || pack.matches(text) || boxes.matches(text) ||
                    (strength.containsMatchIn(text) && pack.containsMatchIn(text)))
            ) {
                entries.last().second.add(packaging)
            }
        }
        return entries.map { (name, lines) ->
            val source = lines.joinToString(" ")
            val detail = source.substringAfter(name)
            val qty = pack.findAll(detail).singleOrNull()?.takeUnless {
                detail.substring(0, it.range.first).endsWith("/")
            }
            val unit = qty?.groupValues?.get(2).orEmpty()
            val perBox = qty?.let {
                it.groupValues[1].toInt() * (it.groupValues[3].toIntOrNull() ?: 1)
            }?.takeIf { it > 0 }
            val specification = listOfNotNull(
                strength.findAll(detail).singleOrNull()?.value,
                perBox?.let { "$it$unit" }
            ).joinToString(" × ")
            ScannedMedicine(
                name, specification,
                approval.findAll(source).singleOrNull()?.let { "国药准字" + it.groupValues[1].uppercase() }.orEmpty(),
                perBox, unit,
                boxes.findAll(detail).singleOrNull()?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 },
                source
            )
        }
    }
}
