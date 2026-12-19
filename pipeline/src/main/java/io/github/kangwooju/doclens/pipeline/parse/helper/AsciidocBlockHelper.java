package io.github.kangwooju.doclens.pipeline.parse.helper;

import java.util.ArrayList;
import java.util.List;

import org.jsoup.nodes.Element;
import org.springframework.stereotype.Component;

/**
 * 일반 Asciidoctor 모드에서 변환한 HTML의 블록 배치를 본문 순회가 읽는 모양으로 바꿈
 * 블록이 든 목록은 문단과 블록으로 풀고, primary와 secondary 코드 블록은 탭 그룹으로 묶음
 * 글과 번호가 달라질 수 있는 목록은 그대로 두어 순회가 보류
 */
@Component
public class AsciidocBlockHelper {

    private static final String BLOCKS = "div.listingblock, div.literalblock, div.admonitionblock, table.tableblock";

    private static final String LISTS = "div.ulist, div.olist, div.dlist, div.hdlist, div.qlist";

    private static final String PRIMARY = "div.listingblock.primary:has(> div.title)";

    private static final String SECONDARY = "div.listingblock.secondary:has(> div.title)";

    private static final String TAB_GROUPS = "div.openblock.tabs";

    private static final String CALLOUTS = "div.colist";

    private static final String CALLOUT_NUMBER = ".conum";

    /** 목록을 먼저 풀어야 목록 안 코드 블록이 나란히 놓이므로 탭 묶기는 마지막 */
    public void arrange(Element root) {

        root
                .select(CALLOUTS)
                .forEach(AsciidocBlockHelper::splitCallouts);
        flattenLists(root);
        groupSwitches(root);
    }

    // 블록이 든 ul을 항목 글 문단과 블록으로 풂, 풀면 안쪽 목록은 들여쓰기를, 목록 제목은 글을 잃으므로 있으면 그대로 둠
    private static void flattenLists(Element root) {

        for (Element list : root
                .select("div.ulist")) {
            List<Element> items = list
                    .select("> ul > li");
            boolean hasBlock = items
                    .stream()
                    .anyMatch(item -> item
                            .children()
                            .is(BLOCKS));

            if (!hasBlock || list
                    .selectFirst("> div.title") != null || !list
                            .select("li")
                            .select(LISTS)
                            .isEmpty()) {
                continue;
            }

            for (Element item : items) {
                Element text = item
                        .child(0);
                text
                        .prependText("- ");
                text
                        .wrap("<div class=\"paragraph\"></div>");

                for (Element child : item
                        .children()) {
                    list
                            .before(child);
                }
            }

            list
                    .remove();
        }
    }

    // callout 목록 항목의 첫 블록부터 목록 뒤로 빼고 남은 항목은 새 callout 목록으로
    // 새 목록은 1번부터 세므로 앞 코드의 번호 수가 앞에 남는 항목 수와, 첫 블록의 번호 수가 빠지는 항목 수와 같을 때만 나눔
    private static void splitCallouts(Element callouts) {

        Element first = callouts
                .select("> ol > li > *")
                .stream()
                .filter(child -> child
                        .is(BLOCKS))
                .findFirst()
                .orElse(null);

        if (first == null) {
            return;
        }

        List<Element> rest = first
                .parent()
                .nextElementSiblings();

        if (!rest
                .isEmpty() && (numbers(callouts
                        .previousElementSibling()) != first
                                .parent()
                                .elementSiblingIndex() + 1 || numbers(first) != rest
                                        .size())) {
            return;
        }

        List<Element> moved = new ArrayList<>();
        moved
                .add(first);
        moved
                .addAll(first
                        .nextElementSiblings());

        if (!rest
                .isEmpty()) {
            Element next = callouts
                    .shallowClone();
            next
                    .appendElement("ol")
                    .appendChildren(rest);
            moved
                    .add(next);
        }

        Element previous = callouts;

        for (Element block : moved) {
            previous
                    .after(block);
            previous = block;
        }
    }

    // 요소 하나에 든 callout 번호 수, 요소가 없으면 0
    private static int numbers(Element element) {

        return element == null ? 0 : element
                .select(CALLOUT_NUMBER)
                .size();
    }

    // 제목 있는 primary 코드 블록과 뒤따르는 secondary 코드 블록을 탭 그룹으로, 코드 바로 뒤 callout 목록은 같은 패널, 번호는 include-code 탭 그룹 다음부터
    private static void groupSwitches(Element root) {

        int groups = root
                .select(TAB_GROUPS)
                .size();

        for (Element primary : root
                .select(PRIMARY)) {
            List<List<Element>> panels = panels(primary);

            if (panels
                    .size() == 1) {
                continue;
            }

            List<Element> last = panels
                    .getLast();

            // 마지막 패널에만 있는 설명은 첫 코드에 번호가 있으면 함께 쓰는 설명이라 탭 밖에 남김
            if (panels
                    .getFirst()
                    .size() == 1 && last
                            .size() > 1 && !primary
                                    .select(CALLOUT_NUMBER)
                                    .isEmpty()) {
                last
                        .removeLast();
            }

            groups++;
            Element group = new Element("div")
                    .id("_tabs_" + groups)
                    .attr(
                            "class",
                            "openblock tabs"
                    );
            primary
                    .before(group);
            fillTabs(
                    group,
                    panels
            );
        }
    }

    // primary부터 이어지는 패널별 요소, 요소는 코드 블록 하나와 있으면 callout 목록 하나
    private static List<List<Element>> panels(Element primary) {

        List<List<Element>> panels = new ArrayList<>();
        Element next = primary;

        while (next != null && (next == primary || next
                .is(SECONDARY))) {
            List<Element> panel = new ArrayList<>();
            panel
                    .add(next);
            next = next
                    .nextElementSibling();

            if (next != null && next
                    .is(CALLOUTS)) {
                panel
                        .add(next);
                next = next
                        .nextElementSibling();
            }

            panels
                    .add(panel);
        }

        return panels;
    }

    // 빈 탭 그룹에 탭과 패널 채우기, 탭 라벨은 코드 블록에서 떼어 낸 제목
    private static void fillTabs(
            Element group,
            List<List<Element>> panels
    ) {

        Element content = group
                .appendElement("div")
                .addClass("content");
        Element tabs = content
                .appendElement("div")
                .addClass("tablist")
                .appendElement("ul");

        for (List<Element> panel : panels) {
            Element title = panel
                    .getFirst()
                    .selectFirst("> div.title");
            Element tab = tabs
                    .appendElement("li")
                    .addClass("tab");
            tab
                    .id(group
                            .id() + "_" + tab
                                    .elementSiblingIndex());
            tab
                    .appendChildren(title
                            .childNodes());
            title
                    .remove();
            content
                    .appendElement("div")
                    .addClass("tabpanel")
                    .attr(
                            "aria-labelledby",
                            tab
                                    .id()
                    )
                    .appendChildren(panel);
        }
    }
}
