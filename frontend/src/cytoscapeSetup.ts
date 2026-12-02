import cytoscape from 'cytoscape'
import elk from 'cytoscape-elk'
import fcose from 'cytoscape-fcose'

// Layout extensions are registered once for every view that draws with Cytoscape (graph, data model)
cytoscape.use(fcose)
cytoscape.use(elk)

export default cytoscape
