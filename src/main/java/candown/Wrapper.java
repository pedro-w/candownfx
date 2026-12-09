/*
 * To change this license header, choose License Headers in Project Properties.
 * To change this template file, choose Tools | Templates
 * and open the template in the editor.
 */
package candown;

import org.commonmark.node.Node;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;

/**
 *
 * @author peterhull
 */
public class Wrapper {

    private static final String TEMPLATE = """
                                     <!DOCTYPE html>
                                     <html>
                                     <head>
                                     <style type="text/css">
                                     body { margin: 1em ; font-family: sans-serif}
                                     </style>
                                     </head>
                                     <body>
                                     %s
                                     </body>
                                     </html>
                                     """;

    public Renderer getRenderer() {
        Parser parser = Parser.builder().build();
        HtmlRenderer renderer = HtmlRenderer.builder().build();
        return (String input) -> {
            Node parsed = parser.parse(input);
            return TEMPLATE.formatted(renderer.render(parsed));
        };
    }
}
